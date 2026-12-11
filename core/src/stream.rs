//! Adapter from the desktop decoders' stream interface to Android's bounded buffer.
use crate::{dash_flac::DashFlacSource, hls::HlsSource, opus::OpusSource, range_buffer::{RangeBuffer, RangeReader}};
use bytes::Bytes;
use rodio::Source;
use std::{io::{self, Read, Seek, SeekFrom}, sync::{Arc, atomic::{AtomicBool, Ordering}}, time::Duration};

pub(crate) struct Shared {
    buffer: Arc<RangeBuffer>,
    pub(crate) segments: Option<Arc<[f64]>>,
    pub(crate) duration_ms: u64,
    failed: Arc<AtomicBool>,
}

pub(crate) struct StreamReader {
    reader: Option<RangeReader>,
    failed: Arc<AtomicBool>,
}

impl StreamReader {
    pub(crate) fn new(shared: Arc<Shared>) -> Self {
        Self { reader: shared.buffer.reader(), failed: shared.failed.clone() }
    }

    fn reader(&mut self) -> io::Result<&mut RangeReader> {
        self.reader.as_mut().ok_or_else(|| io::Error::other("stream reader unavailable"))
    }

    pub(crate) fn block_at(&mut self, index: usize) -> io::Result<Bytes> {
        let result = self.reader().and_then(|reader| reader.block_at(index));
        if result.is_err() {
            self.failed.store(true, Ordering::Release);
        }
        result
    }
}

impl Read for StreamReader {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        let result = self.reader().and_then(|reader| reader.read(buffer));
        if result.is_err() {
            self.failed.store(true, Ordering::Release);
        }
        result
    }
}

impl Seek for StreamReader {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        self.reader()?.seek(pos)
    }
}

pub(crate) enum Format {
    DashFlac,
    Hls,
    Opus,
}

pub(crate) fn open(
    buffer: Arc<RangeBuffer>, format: Format, starts: Vec<f64>, duration_ms: u64,
    at_ms: u64, failed: Arc<AtomicBool>,
) -> anyhow::Result<Box<dyn Source + Send>> {
    anyhow::ensure!(duration_ms <= 43_200_000 && at_ms < 43_200_000, "invalid stream duration or position");
    let size = buffer.total();
    let segments: Option<Arc<[f64]>> = match format {
        Format::Opus => {
            anyhow::ensure!(size > 0 && starts.is_empty(), "expected progressive Opus");
            None
        }
        Format::DashFlac | Format::Hls => {
            anyhow::ensure!(buffer.segment_count() == Some(starts.len()), "segment count differs");
            anyhow::ensure!(starts.first() == Some(&0.0) && starts.windows(2).all(|pair| pair[0] <= pair[1]),
                "invalid segment timeline");
            anyhow::ensure!(starts.last().is_some_and(|last| *last < duration_ms as f64 / 1000.0),
                "segment timeline exceeds duration");
            Some(starts.into())
        }
    };
    let shared = Arc::new(Shared { buffer, segments: segments.clone(), duration_ms, failed: failed.clone() });
    let mut source: Box<dyn Source + Send> = match format {
        Format::DashFlac => Box::new(DashFlacSource::open(shared.clone())?),
        Format::Hls => Box::new(HlsSource::new(StreamReader::new(shared.clone()), segments.unwrap(), duration_ms)?),
        Format::Opus => Box::new(OpusSource::new(StreamReader::new(shared.clone()), size, duration_ms)?),
    };
    let duration = source.total_duration().filter(|duration| *duration <= Duration::from_secs(43_200));
    anyhow::ensure!(duration.is_some_and(|duration| Duration::from_millis(at_ms) < duration), "stream duration unavailable or position outside stream");
    if at_ms > 0 {
        source.try_seek(Duration::from_millis(at_ms))?;
    }
    anyhow::ensure!(!failed.load(Ordering::Acquire) && shared.buffer.is_alive(), "stream transport failed");
    Ok(source)
}

#[cfg(test)]
pub(crate) fn test_opus(data: Vec<u8>) -> Box<dyn Source + Send> {
    open_test_opus(data, 1010)
}

#[cfg(test)]
fn open_test_opus(data: Vec<u8>, duration: u64) -> Box<dyn Source + Send> {
    use crate::range_buffer::Work;
    let buffer = RangeBuffer::new(data.len() as u64, false).unwrap();
    while let Work::Fetch(claim) = buffer.claim() {
        assert!(buffer.publish(claim, data[claim.start as usize..=claim.end as usize].to_vec()));
    }
    open(buffer, Format::Opus, Vec::new(), duration, 0, Arc::default()).unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::range_buffer::Work;

    #[test]
    fn direct_opus_uses_webm_or_ogg_demuxer_duration() {
        let webm = include_bytes!("testdata/opus.webm");
        for fixture in [webm.to_vec(), crate::opus::webm_to_ogg(webm).unwrap()] {
            let mut decoder = open_test_opus(fixture, 0);
            assert!((1000..=1030).contains(&decoder.total_duration().unwrap().as_millis()));
            assert!(decoder.next().is_some());
        }
    }

    #[test]
    fn dash_flac_decodes_and_seeks_to_the_same_samples() {
        // Synthetic 48 kHz stereo 440 Hz sine, fragmented by FFmpeg 7.1 at 96 ms.
        let fixture = include_bytes!("testdata/dash-flac.mp4");
        let offsets = [0, 724, 2181, 3626, 5082];
        let make_source = |at_ms| {
            let buffer = RangeBuffer::segmented(4, false).unwrap();
            while let Work::Fetch(claim) = buffer.claim() {
                let bytes = fixture[offsets[claim.index]..offsets[claim.index + 1]].to_vec();
                assert!(buffer.publish(claim, bytes));
            }
            open(buffer, Format::DashFlac, vec![0.0, 0.0, 0.096, 0.192], 288, at_ms, Arc::default()).unwrap()
        };
        let all = make_source(0).collect::<Vec<_>>();
        assert_eq!(all.len(), 27_648);
        assert_eq!(make_source(110).collect::<Vec<_>>(), all[10_560..]);
    }

    #[test]
    fn hls_transport_fixture_decodes_and_seeks_between_segments() {
        let aac = crate::hls::unpack_audio(include_bytes!("hls/testdata/aac.ts")).unwrap();
        let buffer = RangeBuffer::segmented(2, false).unwrap();
        while let Work::Fetch(claim) = buffer.claim() {
            assert!(buffer.publish(claim, aac.to_vec()));
        }
        let mut decoder = open(buffer, Format::Hls, vec![0.0, 0.140], 280, 140, Arc::default()).unwrap();
        assert_eq!(decoder.sample_rate().get(), 44_100);
        assert_eq!(decoder.channels().get(), 2);
        assert!(decoder.next().is_some());
        assert!(decoder.any(|sample| sample.abs() > 0.001));
    }
}

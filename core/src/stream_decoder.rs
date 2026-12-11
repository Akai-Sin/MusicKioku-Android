//! Direct FLAC range decoder. The rodio builder follows the desktop
//! src/stream.rs lossless branch (aef81b7b65530c61516aa288da87d9de59741fe3).
//! No URL resolution, credentials or disk cache. The producer must supply
//! an already validated RangeBuffer; opening/reading can block on ranges.
use crate::{range_buffer::{RangeBuffer,RangeReader},stream_layout::parse_flac_streaminfo};
use rodio::Source;
use std::{io::{self,Read,Seek,SeekFrom},sync::{Arc,atomic::{AtomicBool,Ordering}},time::Duration};

pub(crate) struct CheckedRangeReader{
    reader:RangeReader,
    failed:Arc<AtomicBool>,
}
impl Read for CheckedRangeReader{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        let r=self.reader.read(out);
        if r.is_err(){self.failed.store(true,Ordering::Release);}
        r
    }
}
impl Seek for CheckedRangeReader{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        // Format probes can request an invalid seek; that is not a transport
        // failure. Only actual failed reads latch the playback error.
        self.reader.seek(to)
    }
}
pub(crate) type FlacDecoder=rodio::Decoder<CheckedRangeReader>;
pub(crate) fn open_flac(shared:Arc<RangeBuffer>,at_ms:u64,failed:Arc<AtomicBool>)
    ->Option<(FlacDecoder,Duration,Duration)>{
    if shared.total()<42||at_ms>=43_200_000||!shared.is_alive(){return None;}
    let size=shared.total();
    let mut reader=CheckedRangeReader{reader:shared.reader()?,failed:failed.clone()};
    let mut header=[0u8;42];
    reader.read_exact(&mut header).ok()?;
    // Only raw native FLAC with STREAMINFO first is accepted here. The
    // shared dfLa parser does not imply DASH support.
    if &header[..4]!=b"fLaC"||header[4]&0x7f!=0||header[5..8]!=[0,0,34]{return None;}
    let (rate,channels,depth)=parse_flac_streaminfo(&header)?;
    if !(8000..=192000).contains(&rate)||!(1..=8).contains(&channels)||!(4..=32).contains(&depth){return None;}
    reader.seek(SeekFrom::Start(0)).ok()?;
    let mut decoder=rodio::Decoder::builder()
        .with_data(reader)
        .with_byte_len(size)
        .with_seekable(true)
        .with_gapless(true)
        .build().ok()?;
    let duration=decoder.total_duration()?;
    let at=Duration::from_millis(at_ms);
    if duration.is_zero()||duration>Duration::from_secs(12*3600)||at>=duration||
        decoder.sample_rate().get()!=rate||decoder.channels().get()!=u16::from(channels){return None;}
    if !at.is_zero(){decoder.try_seek(at).ok()?;}
    if failed.load(Ordering::Acquire)||!shared.is_alive(){return None;}
    Some((decoder,at,duration))
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::range_buffer::Work;
    // Synthetic 8 kHz stereo 16-bit, 800 frames of (+8192,-8192).
    // Generated from scratch using FLAC CLI, not recorded music.
    const FIXTURE:&[u8]=&[102,76,97,67,0,0,0,34,16,0,16,0,0,0,16,0,0,16,1,244,2,240,0,0,3,32,33,17,57,193,235,203,208,79,179,59,192,133,209,11,182,65,132,0,0,40,32,0,0,0,114,101,102,101,114,101,110,99,101,32,108,105,98,70,76,65,67,32,49,46,53,46,48,32,50,48,50,53,48,50,49,49,0,0,0,0,255,248,116,24,0,3,31,144,1,0,9,1,0,15,236,196];
    fn flag()->Arc<AtomicBool>{Arc::new(AtomicBool::new(false))}
    fn complete(data:&[u8])->Arc<RangeBuffer>{
        let b=RangeBuffer::new(data.len() as u64,false).unwrap();
        loop{match b.claim(){
            Work::Fetch(c)=>assert!(b.publish(c,data[c.start as usize..=c.end as usize].to_vec())),
            Work::Done=>break,
            Work::Wait=>panic!("unexpected wait"),
        }}
        b
    }
    #[test]
    fn lossless_samples_and_format(){
        let b=complete(FIXTURE);
        let f=flag();
        let (d,at,len)=open_flac(b.clone(),0,f.clone()).expect("valid FLAC");
        assert_eq!(at,Duration::ZERO);
        assert_eq!(len,Duration::from_millis(100));
        let samples:Vec<_>=d.collect();
        assert_eq!(samples.len(),1600);
        for frame in samples.chunks_exact(2){
            assert!((frame[0]-0.25).abs()<0.0001);
            assert!((frame[1]+0.25).abs()<0.0001);
        }
        assert!(!f.load(Ordering::Acquire));
        assert!(!b.is_alive()); // final decoder reader was released
    }
    #[test]
    fn decoder_reads_across_range_boundary(){
        // Insert a legal non-last FLAC PADDING block after STREAMINFO.
        // Audio and the original final VORBIS_COMMENT now arrive in block 1.
        let mut data=FIXTURE[..42].to_vec();
        data.extend_from_slice(&[1,1,0,0]);
        data.resize(data.len()+65536,0);
        data.extend_from_slice(&FIXTURE[42..]);
        let b=complete(&data);
        let (mut d,_,_)=open_flac(b,0,flag()).unwrap();
        assert!((d.next().unwrap()-0.25).abs()<0.0001);
        assert!((d.next().unwrap()+0.25).abs()<0.0001);
        assert_eq!(d.count(),1598);
    }
    #[test]
    fn rejects_non_flac_bad_metadata_and_outside_seek(){
        assert!(open_flac(complete(&[0;64]),0,flag()).is_none());
        let mut invalid=FIXTURE.to_vec();
        invalid[7]=33;
        assert!(open_flac(complete(&invalid),0,flag()).is_none());
        assert!(open_flac(complete(FIXTURE),100,flag()).is_none());
    }
    #[test]
    fn transport_failure_is_not_clean_eof(){
        let b=RangeBuffer::new(65536,false).unwrap();
        let f=flag();
        let mut r=CheckedRangeReader{reader:b.reader().unwrap(),failed:f.clone()};
        b.cancel();
        assert!(r.read(&mut [0u8;1]).is_err());
        assert!(f.load(Ordering::Acquire));
    }
}

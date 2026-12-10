//! Portable portions of desktop src/stream.rs, pinned at aef81b7b65530c61516aa288da87d9de59741fe3.
//! Range geometry, head configuration, window predicate and FLAC STREAMINFO
//! parser are from PC. The Android memory/reader/producer adapter lives in
//! range_buffer.rs; there is no network client or provider resolver here.
pub(crate) const BLOCK: u64 = 256 * 1024;
pub(crate) const FIRST: u64 = 64 * 1024;
pub(crate) const WORKERS: usize = 4;
pub(crate) const AHEAD: usize = 40;
pub(crate) const BEHIND: usize = 8;

const HEAD_BLOCKS: usize = 4;
static HEAD_BLOCKS_CFG: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(HEAD_BLOCKS);

pub fn set_head_blocks(n: usize) {
    HEAD_BLOCKS_CFG.store(n.clamp(1, 12), std::sync::atomic::Ordering::Relaxed);
}

pub fn head_blocks() -> usize {
    HEAD_BLOCKS_CFG.load(std::sync::atomic::Ordering::Relaxed)
}

/// Block `idx`'s first byte in a file.
pub(crate) fn block_start(idx: usize) -> u64 {
    if idx == 0 { 0 } else { FIRST + (idx as u64 - 1) * BLOCK }
}

/// The block holding byte `pos` of a file.
pub(crate) fn block_of(pos: u64) -> usize {
    if pos < FIRST { 0 } else { 1 + ((pos - FIRST) / BLOCK) as usize }
}

/// How many blocks a file of `total` bytes takes.
pub(crate) fn block_count(total: u64) -> usize {
    if total == 0 { 0 } else { block_of(total - 1) + 1 }
}


/// Parses `(sample_rate, channels, bits_per_sample)` from a raw `fLaC` STREAMINFO
/// block or an ISO-BMFF `dfLa` box header. Returns `None` if unrecognized.
pub fn parse_flac_streaminfo(buf: &[u8]) -> Option<(u32, u8, u8)> {
    let parse_at = |streaminfo: &[u8]| -> Option<(u32, u8, u8)> {
        if streaminfo.len() < 14 {
            return None;
        }
        let v = u32::from_be_bytes([streaminfo[10], streaminfo[11], streaminfo[12], streaminfo[13]]);
        let sample_rate = v >> 12;
        let channels = ((v >> 9) & 0x7) as u8 + 1;
        let bps = ((v >> 4) & 0x1F) as u8 + 1;
        if sample_rate == 0 || bps < 4 {
            return None;
        }
        Some((sample_rate, channels, bps))
    };

    if buf.len() >= 22 && &buf[..4] == b"fLaC" && (buf[4] & 0x7F) == 0 {
        return parse_at(&buf[8..]);
    }
    if let Some(pos) = buf.windows(4).position(|w| w == b"dfLa") {
        let block = pos + 8;
        if buf.len() >= block + 18 && (buf[block] & 0x7F) == 0 {
            return parse_at(&buf[block + 4..]);
        }
    }
    None
}


pub(crate) fn in_window(windowed:bool,wants:&[(u64,usize)],i:usize)->bool {
    !windowed || wants.is_empty() || wants.iter().any(|&(_, w)| i + BEHIND >= w && i < w + AHEAD)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn desktop_block_boundaries() {
        assert_eq!(block_count(0),0);
        for i in 0..1000 {
            assert_eq!(block_of(block_start(i)),i);
            assert_eq!(block_count(block_start(i)+1),i+1);
            assert_eq!(block_of(block_start(i+1)-1),i);
        }
        assert_eq!(block_start(1),65536);
        assert_eq!(block_start(2),327680);
    }
    #[test]
    fn desktop_window_bounds() {
        assert!(in_window(false,&[(0,100)],0));
        assert!(!in_window(true,&[(0,100)],91));
        assert!(in_window(true,&[(0,100)],92));
        assert!(in_window(true,&[(0,100)],139));
        assert!(!in_window(true,&[(0,100)],140));
        assert!(in_window(true,&[(0,100),(1,200)],200));
    }
    #[test]
    fn flac_streaminfo_raw_and_fragmented() {
        let mut raw=vec![0u8;42];
        raw[..4].copy_from_slice(b"fLaC");
        raw[7]=34;
        let value=(96000u32<<12)|(1<<9)|(23<<4);
        raw[18..22].copy_from_slice(&value.to_be_bytes());
        assert_eq!(parse_flac_streaminfo(&raw),Some((96000,2,24)));
        let mut dash=vec![0u8;46];
        dash[..4].copy_from_slice(b"dfLa");
        dash[8..].copy_from_slice(&raw[4..]);
        assert_eq!(parse_flac_streaminfo(&dash),Some((96000,2,24)));
        assert_eq!(parse_flac_streaminfo(&raw[..21]),None);
        raw[18..22].fill(0);
        assert_eq!(parse_flac_streaminfo(&raw),None);
    }
}

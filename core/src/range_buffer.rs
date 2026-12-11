//! Android adapter for the PC seek-aware block buffer.
//! No HTTP, credentials, URLs or provider-specific logic. Producers must obtain
//! authorized bytes and validate the HTTP response before publishing them.
use std::{io::{self,Read,Seek,SeekFrom},sync::{Arc,Condvar,Mutex},time::{Duration,Instant}};
use bytes::Bytes;
use crate::stream_layout::{block_count,block_of,block_start,head_blocks,in_window,BLOCK,WORKERS};

/// PC stream.rs: ordinary large-file playback uses a sliding window.
/// Only explicit full-track preload overrides this threshold.
const WINDOWED_FROM:u64=40*1024*1024;
/// Desktop full-preload limit, per stream; not total-process RAM.
pub const MAX_RETAINED:u64=256*1024*1024;
pub const MAX_LENGTH:u64=2*1024*1024*1024;
const MAX_READERS:usize=2;
const READ_TIMEOUT:Duration=Duration::from_secs(20);
const MAX_SEGMENTS: usize = (MAX_LENGTH / BLOCK) as usize;
pub(crate) const MAX_SEGMENT_BYTES: usize = 8 * 1024 * 1024;

#[derive(Clone, Copy)]
enum Layout {
    File(u64),
    Segments,
}

impl Layout {
    fn range(self, index: usize) -> (u64, u64) {
        match self {
            Self::File(total) => (block_start(index), block_start(index + 1).min(total) - 1),
            Self::Segments => (0, 0),
        }
    }

    fn accepts(self, claim: Claim, length: usize) -> bool {
        match self {
            Self::File(_) => length as u64 == claim.end - claim.start + 1,
            Self::Segments => length <= MAX_SEGMENT_BYTES,
        }
    }
}

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub struct Claim {pub index:usize,pub start:u64,pub end:u64,pub(crate) token:u64}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum Work {Fetch(Claim),Wait,Done}
struct Inner {
    blocks:Vec<Option<Bytes>>,
    flights:Vec<Option<u64>>,
    token:u64,
    want:usize,
    wants:Vec<(u64,usize)>,
    next_reader:u64,
    limit:usize,
    windowed:bool,
    retained:u64,
    cancelled:bool,
    error:Option<String>,
}

pub struct RangeBuffer {
    layout:Layout,
    inner:Mutex<Inner>,
    changed:Condvar,
}
impl RangeBuffer {
    pub fn new(total:u64,head_only:bool)->Option<Arc<Self>>{
        if total==0||total>MAX_LENGTH{return None;}
        Some(Self::build(Layout::File(total),block_count(total),total>WINDOWED_FROM,head_only))
    }

    /// One block per HLS or DASH segment. DASH includes its init segment at zero.
    pub fn segmented(count: usize, head_only: bool) -> Option<Arc<Self>> {
        if !(1..=MAX_SEGMENTS).contains(&count) {
            return None;
        }
        Some(Self::build(Layout::Segments, count, count as u64 > WINDOWED_FROM / BLOCK, head_only))
    }

    fn build(layout: Layout, n: usize, windowed: bool, head_only: bool) -> Arc<Self> {
        Arc::new(Self{layout,inner:Mutex::new(Inner{
            blocks:(0..n).map(|_|None).collect(),flights:vec![None;n],token:0,want:0,
            wants:Vec::new(),next_reader:0,limit:if head_only{head_blocks().min(n)}else{n},
            windowed,retained:0,cancelled:false,error:None,
        }),changed:Condvar::new()})
    }
    pub fn total(&self)->u64{
        match self.layout { Layout::File(total) => total, Layout::Segments => 0 }
    }
    pub(crate) fn segment_count(&self) -> Option<usize> {
        matches!(self.layout, Layout::Segments).then(|| self.inner.lock().unwrap().blocks.len())
    }
    pub fn is_alive(&self)->bool{let x=self.inner.lock().unwrap();!x.cancelled&&x.error.is_none()}
    pub fn retained(&self)->u64{self.inner.lock().unwrap().retained}
    /// The desktop warm-head gate: all initial configured blocks must be
    /// present, not just the first response or the total downloaded bytes.
    fn head_ready_locked(x:&Inner)->bool{
        !x.cancelled&&x.error.is_none()&&
            x.blocks.iter().take(head_blocks()).all(Option::is_some)
    }
    /// Non-blocking with respect to network I/O. Use this on the output
    /// worker to decide whether a speculative source is ready to stage.
    pub fn head_ready(&self)->bool{
        Self::head_ready_locked(&self.inner.lock().unwrap())
    }
    /// True only while the complete buffer is still valid. Large windowed
    /// sources may evict old blocks; retained bytes alone are not readiness.
    pub fn is_complete(&self)->bool{
        let x=self.inner.lock().unwrap();
        !x.cancelled&&x.error.is_none()&&x.blocks.iter().all(Option::is_some)
    }
    /// Desktop warm_head adaptation for a speculative preparation worker,
    /// never the AudioTrack renderer. The caller supplies a time budget;
    /// cancellation/failure wakes the waiter and returns false immediately.
    pub fn warm_head(&self,max_wait:Duration)->bool{
        let started=Instant::now();
        let mut x=self.inner.lock().unwrap();
        loop{
            if x.cancelled||x.error.is_some(){return false;}
            if Self::head_ready_locked(&x){return true;}
            let left=max_wait.saturating_sub(started.elapsed());
            if left.is_zero(){return false;}
            let (guard,_)=self.changed.wait_timeout(x,left.min(READ_TIMEOUT)).unwrap();
            x=guard;
        }
    }
    pub fn enable_full_preload(&self)->bool{
        let mut x=self.inner.lock().unwrap();
        if x.cancelled||x.error.is_some()||!x.wants.is_empty()||self.total()>MAX_RETAINED{return false;}
        x.limit=x.blocks.len();x.windowed=false;
        self.changed.notify_all();true
    }
    pub fn claim(&self)->Work{
        let mut x=self.inner.lock().unwrap();
        if x.cancelled||x.error.is_some(){return Work::Done;}
        if x.flights.iter().filter(|v|v.is_some()).count()>=WORKERS{return Work::Wait;}
        let n=x.blocks.len();
        let start=x.want.min(n-1);
        let mut missing=false;
        // Desktop's cyclic priority: begin at the most recent reader request.
        for i in (start..n).chain(0..start){
            if x.blocks[i].is_some()||x.flights[i].is_some(){continue;}
            missing=true;
            if i<x.limit&&in_window(x.windowed,&x.wants,i){
                // Large, unopened streams must not fill beyond the head window.
                if x.windowed&&x.wants.is_empty()&&i>=head_blocks(){continue;}
                x.token=x.token.wrapping_add(1);
                let token=x.token;x.flights[i]=Some(token);
                let (start,end)=self.layout.range(i);
                return Work::Fetch(Claim{index:i,start,end,token});
            }
        }
        if missing||x.flights.iter().any(Option::is_some)||(x.windowed&&!x.wants.is_empty()){Work::Wait}else{Work::Done}
    }
    fn valid_claim(&self,x:&Inner,c:Claim)->bool{
        x.flights.get(c.index).copied().flatten()==Some(c.token)&&
            (c.start,c.end)==self.layout.range(c.index)
    }
    /// Reject late/duplicate claims and incomplete or oversized range bodies.
    pub fn publish(&self,c:Claim,data:Vec<u8>)->bool{
        let mut x=self.inner.lock().unwrap();
        if !self.valid_claim(&x,c){return false;}
        x.flights[c.index]=None;
        if x.cancelled||x.error.is_some()||!self.layout.accepts(c,data.len()){
            self.changed.notify_all();return false;
        }
        Self::evict(&mut x);
        // A seek may have made this in-flight range irrelevant.
        if !in_window(x.windowed,&x.wants,c.index){
            self.changed.notify_all();return true;
        }
        let bytes=data.len() as u64;
        if x.retained.saturating_add(bytes)>MAX_RETAINED{
            x.error=Some("stream cache budget exceeded".into());
            self.changed.notify_all();return false;
        }
        x.blocks[c.index]=Some(Bytes::from(data));x.retained+=bytes;
        self.changed.notify_all();true
    }
    /// Retry the same range later. A stale completion cannot overwrite it.
    pub fn retry(&self,c:Claim)->bool{
        let mut x=self.inner.lock().unwrap();
        if !self.valid_claim(&x,c){return false;}
        x.flights[c.index]=None;self.changed.notify_all();true
    }
    pub fn cancel(&self){self.inner.lock().unwrap().cancelled=true;self.changed.notify_all();}
    pub fn fail(&self,message:String){
        self.inner.lock().unwrap().error=Some(message);self.changed.notify_all();
    }
    fn evict(x:&mut Inner){
        if !x.windowed||x.wants.is_empty(){return;}
        for i in 0..x.blocks.len(){
            if !in_window(x.windowed,&x.wants,i){
                if let Some(data)=x.blocks[i].take(){x.retained-=data.len() as u64;}
            }
        }
    }
    pub fn reader(self:&Arc<Self>)->Option<RangeReader>{
        let mut x=self.inner.lock().unwrap();
        if x.cancelled||x.error.is_some()||x.wants.len()>=MAX_READERS{return None;}
        let id=x.next_reader;x.next_reader=x.next_reader.wrapping_add(1);
        x.wants.push((id,0));x.limit=x.blocks.len();
        self.changed.notify_all();
        Some(RangeReader{shared:self.clone(),id,pos:0})
    }
}

pub struct RangeReader{shared:Arc<RangeBuffer>,id:u64,pos:u64}
impl RangeReader{
    fn prioritize(x:&mut Inner,id:u64,index:usize){
        x.want=index;
        if let Some(w)=x.wants.iter_mut().find(|(i,_)|*i==id){w.1=index;}
        RangeBuffer::evict(x);
    }

    /// Returns a complete segment (or the first range block for format probing).
    pub(crate) fn block_at(&mut self, index: usize) -> io::Result<Bytes> {
        let mut state = self.shared.inner.lock().unwrap();
        if index >= state.blocks.len() {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "stream block outside source"));
        }
        Self::prioritize(&mut state, self.id, index);
        self.shared.changed.notify_all();
        let deadline = Instant::now() + READ_TIMEOUT;
        loop {
            if state.cancelled {
                return Err(io::Error::other("stream cancelled"));
            }
            if let Some(error) = &state.error {
                return Err(io::Error::other(error.clone()));
            }
            if let Some(block) = &state.blocks[index] {
                return Ok(block.clone());
            }
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Err(io::Error::new(io::ErrorKind::TimedOut, "missing stream block"));
            }
            let (guard, _) = self.shared.changed.wait_timeout(state, left).unwrap();
            state = guard;
        }
    }
}
impl Read for RangeReader{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        if out.is_empty()||self.pos>=self.shared.total(){return Ok(0);}
        let idx=block_of(self.pos);
        let block=self.block_at(idx)?;
        let off=(self.pos-block_start(idx)) as usize;
        let n=out.len().min(block.len()-off);
        out[..n].copy_from_slice(&block[off..off+n]);self.pos+=n as u64;
        Ok(n)
    }
}
impl Seek for RangeReader{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        let new=match to{
            SeekFrom::Start(p)=>i128::from(p),
            SeekFrom::End(off)=>i128::from(self.shared.total())+i128::from(off),
            SeekFrom::Current(off)=>i128::from(self.pos)+i128::from(off),
        };
        if new<0||new>i128::from(self.shared.total()){return Err(io::Error::new(io::ErrorKind::InvalidInput,"seek outside stream"));}
        self.pos=new as u64;
        let mut x=self.shared.inner.lock().unwrap();
        if self.pos<self.shared.total(){Self::prioritize(&mut x,self.id,block_of(self.pos));}
        self.shared.changed.notify_all();Ok(self.pos)
    }
}
impl Drop for RangeReader{
    fn drop(&mut self){
        let mut x=self.shared.inner.lock().unwrap();
        x.wants.retain(|&(id,_)|id!=self.id);
        if x.wants.is_empty(){x.cancelled=true;}
        else{RangeBuffer::evict(&mut x);}
        self.shared.changed.notify_all();
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn claim(b:&RangeBuffer)->Claim{match b.claim(){Work::Fetch(c)=>c,other=>panic!("expected claim, got {other:?}")}}
    fn put(b:&RangeBuffer,c:Claim,v:u8){assert!(b.publish(c,vec![v;(c.end-c.start+1) as usize]));}
    #[test]
    fn segments_share_claim_priority_and_retention_without_fixed_byte_lengths() {
        let count = (WINDOWED_FROM / BLOCK) as usize + 1;
        let buffer = RangeBuffer::segmented(count, true).unwrap();
        assert_eq!(buffer.segment_count(), Some(count));
        assert!(buffer.inner.lock().unwrap().windowed);
        let first = claim(&buffer);
        assert_eq!((first.index, first.start, first.end), (0, 0, 0));
        assert!(buffer.publish(first, vec![17; 300]));
        let mut reader = buffer.reader().unwrap();
        assert_eq!(reader.block_at(0).unwrap().len(), 300);
        let worker = std::thread::spawn(move || reader.block_at(100));
        let deadline = Instant::now() + Duration::from_secs(5);
        while buffer.inner.lock().unwrap().want != 100 && Instant::now() < deadline {
            std::thread::yield_now();
        }
        let target = claim(&buffer);
        assert_eq!(target.index, 100);
        assert!(buffer.publish(target, vec![5; 1025]));
        assert_eq!(worker.join().unwrap().unwrap().len(), 1025);
        assert_eq!(buffer.retained(), 1025);
    }
    #[test]
    fn ranges_exact_and_stale_claim_rejected(){
        let b=RangeBuffer::new(65536+3,false).unwrap();
        let a=claim(&b);assert_eq!((a.start,a.end),(0,65535));
        let t=claim(&b);assert_eq!((t.start,t.end),(65536,65538));
        assert_eq!(b.claim(),Work::Wait);
        assert!(!b.publish(t,vec![0;2]));
        let retry=claim(&b);assert_ne!(retry,t);
        assert!(!b.publish(t,vec![0;3]));
        put(&b,a,1);put(&b,retry,2);assert_eq!(b.claim(),Work::Done);
        let mut r=b.reader().unwrap();
        r.seek(SeekFrom::Start(65535)).unwrap();let mut out=[0;4];
        r.read_exact(&mut out).unwrap();assert_eq!(out,[1,2,2,2]);
        assert_eq!(r.read(&mut out).unwrap(),0);
        assert!(r.seek(SeekFrom::End(1)).is_err());
        assert!(r.seek(SeekFrom::Start(u64::MAX)).is_err());
    }
    #[test]
    fn seek_priority_window_and_bounded_readers(){
        let b=RangeBuffer::new(128*1024*1024,true).unwrap();
        // Ordinary streaming remains windowed unless explicitly promoted.
        assert!(b.inner.lock().unwrap().windowed);
        let a=claim(&b);put(&b,a,1);
        let mut r=b.reader().unwrap();let second=b.reader().unwrap();
        assert!(b.reader().is_none());
        r.seek(SeekFrom::Start(block_start(200))).unwrap();
        let c=claim(&b);assert_eq!(c.index,200);put(&b,c,7);
        let mut value=[0];r.read_exact(&mut value).unwrap();assert_eq!(value,[7]);
        drop(second);assert_eq!(b.retained(),block_start(201)-block_start(200));
        assert!(b.retained()<=MAX_RETAINED);
        drop(r);assert_eq!(b.claim(),Work::Done);
    }
    #[test]
    fn at_most_four_in_flight_and_retry(){
        let b=RangeBuffer::new(4*1024*1024,false).unwrap();
        let claims:Vec<_>=(0..4).map(|_|claim(&b)).collect();
        assert_eq!(b.claim(),Work::Wait);
        assert!(b.retry(claims[0]));let next=claim(&b);assert_eq!(next.index,claims[0].index);
        assert_ne!(next,claims[0]);assert!(!b.retry(claims[0]));
        b.cancel();assert_eq!(b.claim(),Work::Done);
    }
    #[test]
    fn cancellation_and_failure_wake_reader(){
        let b=RangeBuffer::new(65536,false).unwrap();let mut reader=b.reader().unwrap();
        let worker=std::thread::spawn(move||reader.read(&mut [0;1]).unwrap_err());
        b.cancel();assert!(worker.join().unwrap().to_string().contains("cancelled"));
        let b=RangeBuffer::new(65536,false).unwrap();let mut reader=b.reader().unwrap();
        b.fail("network unavailable".into());assert!(reader.read(&mut [0;1]).is_err());
    }
    #[test]
    fn warm_head_requires_contiguous_initial_blocks(){
        let count=head_blocks();
        let b=RangeBuffer::new(block_start(count+2),true).unwrap();
        assert!(!b.head_ready());
        assert!(!b.warm_head(Duration::ZERO));
        let first=claim(&b);
        assert_eq!(first.index,0);
        // Publish the remaining head before block zero. Out-of-order
        // producer completion must never advertise a warm source early.
        for _ in 1..count{let c=claim(&b);put(&b,c,7);}
        assert!(!b.head_ready());
        put(&b,first,1);
        assert!(b.head_ready());
        assert!(b.warm_head(Duration::ZERO));
        assert!(!b.is_complete());
        assert_eq!(b.claim(),Work::Wait);
        assert!(b.enable_full_preload());
        loop{match b.claim(){Work::Fetch(c)=>put(&b,c,2),Work::Done=>break,Work::Wait=>panic!("unexpected wait")}}
        assert!(b.is_complete());
    }
    #[test]
    fn warm_head_short_source_and_terminal_state(){
        let b=RangeBuffer::new(42,true).unwrap();
        let c=claim(&b);put(&b,c,9);
        assert!(b.head_ready());
        assert!(b.is_complete());
        b.fail("stale validator".into());
        assert!(!b.head_ready());
        assert!(!b.is_complete());
        assert!(!b.warm_head(Duration::from_secs(1)));
        let b=RangeBuffer::new(42,true).unwrap();
        let c=claim(&b);put(&b,c,9);
        b.cancel();
        assert!(!b.head_ready());
        assert!(!b.is_complete());
    }
    #[test]
    fn warm_head_waits_off_output_worker_and_wakes_on_cancel(){
        let b=RangeBuffer::new(42,true).unwrap();
        let other=b.clone();
        let t=std::thread::spawn(move||other.warm_head(Duration::from_secs(2)));
        let c=claim(&b);put(&b,c,9);
        assert!(t.join().unwrap());
        let b=RangeBuffer::new(42,true).unwrap();
        let other=b.clone();
        let t=std::thread::spawn(move||other.warm_head(Duration::from_secs(2)));
        b.cancel();
        assert!(!t.join().unwrap());
        let b=RangeBuffer::new(42,true).unwrap();
        assert!(!b.warm_head(Duration::from_millis(1)));
    }
    #[test]
    fn desktop_full_preload_boundary_and_window_policy(){
        assert_eq!(MAX_RETAINED,256*1024*1024);
        assert_eq!(WINDOWED_FROM,40*1024*1024);
        let normal=RangeBuffer::new(WINDOWED_FROM,false).unwrap();
        assert!(!normal.inner.lock().unwrap().windowed);
        let large=RangeBuffer::new(WINDOWED_FROM+1,true).unwrap();
        assert!(large.inner.lock().unwrap().windowed);
        assert_eq!(large.retained(),0);
        let max=RangeBuffer::new(MAX_RETAINED,true).unwrap();
        assert!(max.inner.lock().unwrap().windowed);
        assert!(max.enable_full_preload());
        {
            let x=max.inner.lock().unwrap();
            assert!(!x.windowed);
            assert_eq!(x.limit,x.blocks.len());
            assert_eq!(x.retained,0); // no up-front audio allocation
        }
        let over=RangeBuffer::new(MAX_RETAINED+1,true).unwrap();
        assert!(!over.enable_full_preload());
        for _ in 0..head_blocks(){let c=claim(&over);put(&over,c,1);}
        assert!(over.head_ready());
        assert_eq!(over.claim(),Work::Wait);
        assert!(over.retained()<=block_start(head_blocks()));
        let r=over.reader().unwrap();
        assert!(!over.enable_full_preload());
        drop(r);
    }
    #[test]
    fn explicit_preload_retains_bytes_above_old_android_limit(){
        let size=41*1024*1024;
        let b=RangeBuffer::new(size,true).unwrap();
        assert!(b.enable_full_preload());
        loop{match b.claim(){
            Work::Fetch(c)=>put(&b,c,7),
            Work::Done=>break,
            Work::Wait=>panic!("unexpected wait"),
        }}
        assert_eq!(b.retained(),size);
        assert!(b.is_complete());
        let mut r=b.reader().unwrap();
        r.seek(SeekFrom::End(-1)).unwrap();
        let mut value=[0];r.read_exact(&mut value).unwrap();
        assert_eq!(value,[7]);
        assert_eq!(b.retained(),size);
    }
    #[test]
    fn preload_bounds_and_limits(){
        assert!(RangeBuffer::new(0,false).is_none());
        assert!(RangeBuffer::new(MAX_LENGTH+1,false).is_none());
        let b=RangeBuffer::new(8*1024*1024,true).unwrap();
        assert!(b.enable_full_preload());
        loop{match b.claim(){Work::Fetch(c)=>put(&b,c,0),Work::Done=>break,Work::Wait=>panic!("unexpected wait")}}
        assert_eq!(b.retained(),8*1024*1024);
    }
}

//! Android SAF adapter for the PC generic Rodio decoder.
use crate::cue_math::{self,Tail};
use jni::{JNIEnv,objects::{JObject,JLongArray},sys::{jint,jlong,jboolean,JNI_TRUE,JNI_FALSE}};
use rodio::Source;
use std::{fs::File,io::{self,Read,Seek,SeekFrom},os::{fd::BorrowedFd,unix::fs::FileExt},time::{Duration,Instant},sync::{Arc,atomic::{AtomicBool,Ordering}},panic::{catch_unwind,AssertUnwindSafe}};
const PROBE_LIMIT:Duration=Duration::from_secs(7);
const IO_LIMIT:u64=128*1024*1024;
struct Region{file:File,start:u64,len:u64,pos:u64,read:u64,deadline:Instant,failed:Arc<AtomicBool>}
impl Region{
    fn check(&self)->io::Result<()>{
        if Instant::now()>=self.deadline||self.read>=IO_LIMIT{self.failed.store(true,Ordering::Relaxed);return Err(io::Error::other("local cue probe budget"))}Ok(())
    }
}
impl Read for Region{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        self.check()?;
        let n=out.len().min((self.len-self.pos).min(IO_LIMIT-self.read).min(usize::MAX as u64) as usize);
        if n==0{return Ok(0)}
        let got=match self.file.read_at(&mut out[..n],self.start+self.pos){
            Ok(0)=>{self.failed.store(true,Ordering::Relaxed);return Err(io::Error::new(io::ErrorKind::UnexpectedEof,"asset truncated"));}
            Ok(n)=>n,
            Err(e)=>{self.failed.store(true,Ordering::Relaxed);return Err(e);}
        };
        self.pos+=got as u64;self.read+=got as u64;Ok(got)
    }
}
impl Seek for Region{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        self.check()?;
        let pos=match to{SeekFrom::Start(n)=>n as i128,SeekFrom::Current(n)=>self.pos as i128+n as i128,SeekFrom::End(n)=>self.len as i128+n as i128};
        if pos<0||pos>self.len as i128{return Err(io::Error::other("outside authorized asset region"))}
        self.pos=pos as u64;Ok(self.pos)
    }
}
fn probe(fd:i32,start:i64,len:i64,track_ms:i64,base_ms:i32,mode:i32)->Option<[i64;4]>{
    if fd<0||start<0||len<=0||!(0..=2).contains(&mode){return None;}
    // The Java owner keeps the descriptor open for this synchronous call.
    let borrowed=unsafe{BorrowedFd::borrow_raw(fd)};
    let file=File::from(borrowed.try_clone_to_owned().ok()?);
    let meta=file.metadata().ok()?;
    let (start,len)=(start as u64,len as u64);
    if !meta.is_file()||start.checked_add(len)?>meta.len(){return None;}
    let deadline=Instant::now()+PROBE_LIMIT;
    let failed=Arc::new(AtomicBool::new(false));
    let reader=Region{file,start,len,pos:0,read:0,deadline,failed:failed.clone()};
    let mut dec=rodio::Decoder::builder().with_data(reader).with_byte_len(len)
        .with_seekable(true).with_gapless(true).build().ok()?;
    let ch=dec.channels().get() as usize;
    let rate=dec.sample_rate().get();
    if !(1..=8).contains(&ch)||!(8000..=192000).contains(&rate){return None;}
    let length=dec.total_duration()?;
    if length.is_zero()||length>Duration::from_secs(12*3600){return None;}
    if mode!=2{
        let max=length.saturating_sub(cue_math::LEAD_MARGIN).min(cue_math::MAX_LEAD);
        let threshold=if mode==1{-46.0}else{-60.0};
        let mut samples=0usize;
        let skipped=cue_math::skip_lead_at(&mut dec.by_ref().inspect(|_|samples+=1),ch,rate,max,threshold);
        let expected=(skipped.as_nanos()*rate as u128/1_000_000_000) as usize*ch;
        if samples<expected||samples%ch!=0||failed.load(Ordering::Relaxed)||Instant::now()>=deadline{return None;}
        // If the decoder stopped before the budget, distinguish a valid onset from early EOF.
        if skipped<max && dec.next().is_none(){return None;}
        if failed.load(Ordering::Relaxed)||Instant::now()>=deadline{return None;}
        return Some([skipped.min(max).as_millis() as i64,0,0,0]);
    }
    if track_ms<=0||base_ms<1000||base_ms>12000{return None;}
    let known=Duration::from_millis(track_ms as u64);
    if known.abs_diff(length)>Duration::from_secs(1){return None;}
    let from=length.saturating_sub(cue_math::TAIL);
    if !from.is_zero(){dec.try_seek(from).ok()?;}
    let expected=((length-from).as_secs_f64()*rate as f64*ch as f64) as usize;
    let tolerance=rate as usize*ch;
    let cap=expected.checked_add(tolerance)?;
    let mut n=0usize;
    let lvls=cue_math::levels(&mut dec.by_ref().take(cap).inspect(|_|n+=1),ch,rate);
    if n==0||n<expected.saturating_sub(tolerance)||n>=cap||failed.load(Ordering::Relaxed)||Instant::now()>=deadline{return None;}
    let tail=Tail::measure(&lvls,cue_math::TAIL_WINDOW);
    let bpm=cue_math::bpm(&lvls);
    let auto_ms=crate::mix::automix_transition_ms(base_ms as u32,tail.fade.as_millis() as u32,bpm);
    Some([tail.silence.as_millis() as i64,tail.fade.as_millis() as i64,auto_ms as i64,bpm.map_or(0,|b|(b*100.0).round() as i64)])
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_DesktopCueProbe_nativeProbe(
    env:JNIEnv,_obj:JObject,fd:jint,start:jlong,len:jlong,duration:jlong,base:jint,mode:jint,result:JLongArray)->jboolean{
    let ok=catch_unwind(AssertUnwindSafe(||{
        if env.get_array_length(&result).ok()!=Some(4){return false;}
        let Some(v)=probe(fd,start,len,duration,base,mode)else{return false;};
        env.set_long_array_region(&result,0,&v).is_ok()
    })).unwrap_or(false);
    if ok{JNI_TRUE}else{JNI_FALSE}
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn asset_region_cannot_escape(){
        let path=std::env::temp_dir().join(format!("musickioku-cue-{}-{}",std::process::id(),std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        {use std::io::Write;let mut f=std::fs::OpenOptions::new().create_new(true).write(true).open(&path).unwrap();f.write_all(b"xxabcdefyy").unwrap();}
        let file=File::open(&path).unwrap();
        let _=std::fs::remove_file(path);
        let mut r=Region{file,start:2,len:6,pos:0,read:0,deadline:Instant::now()+PROBE_LIMIT,failed:Arc::new(AtomicBool::new(false))};
        let mut out=vec![];r.read_to_end(&mut out).unwrap();
        assert_eq!(&out,b"abcdef");assert!(r.seek(SeekFrom::End(1)).is_err());
        assert!(r.seek(SeekFrom::Start(7)).is_err());assert_eq!(r.seek(SeekFrom::End(-2)).unwrap(),4);
        let mut tail=[0;2];r.read_exact(&mut tail).unwrap();assert_eq!(&tail,b"ef");
    }
}

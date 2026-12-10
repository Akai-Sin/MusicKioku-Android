//! Android SAF adapter for the PC generic Rodio decoder.
use crate::cue_math::{self,Tail};
use jni::{JNIEnv,objects::{JObject,JLongArray},sys::{jint,jlong,jboolean,JNI_TRUE,JNI_FALSE}};
use rodio::Source;
use std::{fs::File,io::{self,Read,Seek,SeekFrom},os::{fd::BorrowedFd,unix::fs::FileExt},time::{Duration,Instant},sync::{Arc,atomic::{AtomicBool,Ordering}},panic::{catch_unwind,AssertUnwindSafe}};
const PROBE_LIMIT:Duration=Duration::from_secs(7);
const IO_LIMIT:u64=128*1024*1024;
const SOURCE_LIMIT:u64=16*1024*1024;
const SOURCE_DEADLINE:Duration=Duration::from_secs(2);
struct Region{file:File,start:u64,len:u64,pos:u64,read:u64,limit:u64,deadline:Instant,failed:Arc<AtomicBool>}
impl Region{
    fn check(&self)->io::Result<()>{
        if Instant::now()>=self.deadline||self.read>=self.limit{self.failed.store(true,Ordering::Relaxed);return Err(io::Error::other("local cue probe budget"))}Ok(())
    }
}
impl Read for Region{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        self.check()?;
        let n=out.len().min((self.len-self.pos).min(self.limit-self.read).min(usize::MAX as u64) as usize);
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
fn open_region(fd:i32,start:i64,len:i64,limit:u64,budget:Duration)->Option<Region>{
    if fd<0||start<0||len<=0{return None;}
    // The Java owner keeps the descriptor open for this synchronous call.
    let borrowed=unsafe{BorrowedFd::borrow_raw(fd)};
    let file=File::from(borrowed.try_clone_to_owned().ok()?);
    let meta=file.metadata().ok()?;
    let (start,len)=(start as u64,len as u64);
    if !meta.is_file()||start.checked_add(len)?>meta.len(){return None;}
    Some(Region{file,start,len,pos:0,read:0,limit,deadline:Instant::now()+budget,failed:Arc::new(AtomicBool::new(false))})
}
fn probe(fd:i32,start:i64,len:i64,track_ms:i64,base_ms:i32,mode:i32)->Option<[i64;4]>{
    if !(0..=2).contains(&mode){return None;}
    let reader=open_region(fd,start,len,IO_LIMIT,PROBE_LIMIT)?;
    let len=reader.len;let deadline=reader.deadline;let failed=reader.failed.clone();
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
/// Read a small PCM window using the same decoder options as native_output.
/// The descriptor is duplicated; the live session is never touched.
fn probe_source(fd:i32,start:i64,len:i64,at_ms:i64)->Option<[i64;3]>{
    if at_ms<0{return None;}
    let reader=open_region(fd,start,len,SOURCE_LIMIT,SOURCE_DEADLINE)?;
    let len=reader.len;let deadline=reader.deadline;let failed=reader.failed.clone();
    let mut dec=rodio::Decoder::builder().with_data(reader).with_byte_len(len)
        .with_seekable(true).with_gapless(true).build().ok()?;
    let channels=dec.channels().get();let rate=dec.sample_rate().get();
    let duration=dec.total_duration()?;
    let at=Duration::from_millis(at_ms as u64);
    if !(1..=8).contains(&channels)||!(8000..=192000).contains(&rate)||
        duration.as_millis()==0||duration>Duration::from_secs(12*3600)||at>=duration{return None;}
    if !at.is_zero(){dec.try_seek(at).ok()?;}
    let mut count=0;
    for v in dec.take(channels as usize*256){
        if !v.is_finite(){return None;}
        count+=1;
    }
    if count==0||count%channels as usize!=0||failed.load(Ordering::Relaxed)||Instant::now()>=deadline{return None;}
    Some([duration.as_millis() as i64,rate as i64,channels as i64])
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_DesktopSourceProbe_nativeInspect(
    env:JNIEnv,_obj:JObject,fd:jint,start:jlong,len:jlong,at:jlong,result:JLongArray)->jboolean{
    let ok=catch_unwind(AssertUnwindSafe(||{
        if env.get_array_length(&result).ok()!=Some(3){return false;}
        let Some(v)=probe_source(fd,start,len,at)else{return false;};
        env.set_long_array_region(&result,0,&v).is_ok()
    })).unwrap_or(false);
    if ok{JNI_TRUE}else{JNI_FALSE}
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn source_probe_accepts_embedded_flac_and_rejects_invalid_region(){
        use std::os::fd::AsRawFd;
        use std::io::Write;
        let path=std::env::temp_dir().join(format!("mk-probe-{}-{}",std::process::id(),std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        // Original synthetic fixture: 1 s of 48 kHz stereo silence, encoded
        // as FLAC. No extra decoder feature beyond the PC configuration.
        let hex=concat!(
            "664c6143000000221000100000000e0000100bb802f00000bb80fe384f668da282694c29a84ebd33481d",
            "84000028200000007265666572656e6365206c6962464c414320312e342e3320323032333036323300000000",
            "fff8ca18007f000000000000ae02fff8ca1801780000000000003977fff8ca18027100000000000000ed",
            "fff8ca1803760000000000009798fff8ca18046300000000000073d9fff8ca180564000000000000e4ac",
            "fff8ca18066d000000000000dd36fff8ca18076a0000000000004a43fff8ca18084700000000000095b1",
            "fff8ca18094000000000000002c4fff8ca180a490000000000003b5efff87a180b0b7fa100000000000082dd");
        let flac:Vec<u8>=(0..hex.len()).step_by(2).map(|i|u8::from_str_radix(&hex[i..i+2],16).unwrap()).collect();
        {let mut f=std::fs::OpenOptions::new().create_new(true).write(true).open(&path).unwrap();
            f.write_all(b"prefix").unwrap();f.write_all(&flac).unwrap();}
        let file=File::open(&path).unwrap();let _=std::fs::remove_file(&path);
        let fd=file.as_raw_fd();let len=flac.len() as i64;
        assert_eq!(probe_source(fd,6,len,0),Some([1000,48000,2]));
        assert_eq!(probe_source(fd,6,len,500),Some([1000,48000,2]));
        assert_eq!(probe_source(fd,6,len,1000),None);
        assert_eq!(probe_source(fd,6,len+1,0),None);
        assert_eq!(probe_source(fd,0,6,0),None);
        assert_eq!(probe_source(fd,6,len,-1),None);
    }
    #[test]fn asset_region_cannot_escape(){
        let path=std::env::temp_dir().join(format!("musickioku-cue-{}-{}",std::process::id(),std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        {use std::io::Write;let mut f=std::fs::OpenOptions::new().create_new(true).write(true).open(&path).unwrap();f.write_all(b"xxabcdefyy").unwrap();}
        let file=File::open(&path).unwrap();
        let _=std::fs::remove_file(path);
        let mut r=Region{file,start:2,len:6,pos:0,read:0,limit:IO_LIMIT,deadline:Instant::now()+PROBE_LIMIT,failed:Arc::new(AtomicBool::new(false))};
        let mut out=vec![];r.read_to_end(&mut out).unwrap();
        assert_eq!(&out,b"abcdef");assert!(r.seek(SeekFrom::End(1)).is_err());
        assert!(r.seek(SeekFrom::Start(7)).is_err());assert_eq!(r.seek(SeekFrom::End(-2)).unwrap(),4);
        let mut tail=[0;2];r.read_exact(&mut tail).unwrap();assert_eq!(&tail,b"ef");
    }
}

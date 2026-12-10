//! Worker-confined JNI transport for the desktop single PCM mixer.
//! No Android UI or MediaSession takeover yet. No network or path opening.
use crate::{desktop_mixer::{DesktopMixer,Normalize},desktop::limiter::LOOKAHEAD_MS};
use jni::{JNIEnv,objects::{JObject,JFloatArray},sys::{jint,jlong,jboolean,JNI_TRUE,JNI_FALSE}};
use rodio::Source;
use std::{cell::RefCell,fs::File,io::{self,Read,Seek,SeekFrom},os::{fd::BorrowedFd,unix::fs::FileExt},
    panic::{catch_unwind,AssertUnwindSafe},sync::{Arc,atomic::{AtomicBool,Ordering}},time::Duration};

struct AssetRegion{file:File,start:u64,len:u64,pos:u64,failed:Arc<AtomicBool>}
impl Read for AssetRegion{
    fn read(&mut self,buf:&mut [u8])->io::Result<usize>{
        let n=buf.len().min((self.len-self.pos).min(usize::MAX as u64) as usize);
        if n==0{return Ok(0);}
        match self.file.read_at(&mut buf[..n],self.start+self.pos){
            Ok(0)=>{self.failed.store(true,Ordering::Relaxed);Err(io::Error::new(io::ErrorKind::UnexpectedEof,"asset truncated"))}
            Ok(n)=>{self.pos+=n as u64;Ok(n)}
            Err(e)=>{self.failed.store(true,Ordering::Relaxed);Err(e)}
        }
    }
}
impl Seek for AssetRegion{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        let pos=match to{SeekFrom::Start(n)=>n as i128,SeekFrom::Current(n)=>self.pos as i128+n as i128,SeekFrom::End(n)=>self.len as i128+n as i128};
        if pos<0||pos>self.len as i128{return Err(io::Error::other("outside authorized asset region"));}
        self.pos=pos as u64;Ok(self.pos)
    }
}
struct Session{
    mixer:DesktopMixer,rate:u32,started:bool,eof:bool,had_pcm:bool,
    drain_frames:usize,failed:Arc<AtomicBool>,
}
impl Session{
    fn new(rate:u32)->Option<Self>{
        Some(Self{mixer:DesktopMixer::new(rate)?,rate,started:false,eof:false,had_pcm:false,
            drain_frames:0,failed:Arc::new(AtomicBool::new(false))})
    }
    fn start<S:Source+Send+'static>(&mut self,source:S,at:Duration)->bool{
        if self.started{return false;}
        self.started=self.mixer.start(source,at,0,false,false,Normalize::Off,None).is_some();
        self.started
    }
    fn read(&mut self,out:&mut [f32])->Option<usize>{
        if !self.started||out.is_empty()||out.len()%2!=0||self.failed.load(Ordering::Relaxed){return None;}
        if !self.eof{
            let n=self.mixer.render(out);
            if self.failed.load(Ordering::Relaxed){return None;}
            self.had_pcm|=n>0;
            if n<out.len(){
                self.eof=true;
                if self.had_pcm{self.drain_frames=(self.rate as usize*LOOKAHEAD_MS as usize/1000).max(2);}
            }
            if n>0{return Some(n);}
        }
        let n=self.drain_frames.min(out.len()/2);
        self.mixer.drain_limiter(&mut out[..n*2]);
        self.drain_frames-=n;
        Some(n*2)
    }
}
thread_local!{static SESSION:RefCell<Option<Session>>=const{RefCell::new(None)};}
fn yes(f:impl FnOnce()->bool)->jboolean{
    if catch_unwind(AssertUnwindSafe(f)).unwrap_or(false){JNI_TRUE}else{JNI_FALSE}
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_create(_env:JNIEnv,_obj:JObject,rate:jint)->jboolean{
    yes(||SESSION.with(|slot|{
        let mut slot=slot.borrow_mut();
        if slot.is_some(){return false;}
        *slot=Session::new(rate as u32);slot.is_some()
    }))
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_close(_env:JNIEnv,_obj:JObject){
    let _=catch_unwind(AssertUnwindSafe(||SESSION.with(|s|{s.borrow_mut().take();})));
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_startLocal(
    _env:JNIEnv,_obj:JObject,fd:jint,start:jlong,len:jlong,at_ms:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if fd<0||start<0||len<=0||at_ms<0{return -1;}
        // Java keeps the descriptor open during this call. Own only the duplicate.
        let Ok(owned)=(unsafe{BorrowedFd::borrow_raw(fd)}).try_clone_to_owned()else{return -1;};
        let file=File::from(owned);
        let Ok(meta)=file.metadata()else{return -1;};
        let (start,len)=(start as u64,len as u64);
        if !meta.is_file()||start.checked_add(len).is_none_or(|end|end>meta.len()){return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if s.started{return -1;}
            let reader=AssetRegion{file,start,len,pos:0,failed:s.failed.clone()};
            let Ok(mut decoder)=rodio::Decoder::builder().with_data(reader).with_byte_len(len)
                .with_seekable(true).with_gapless(true).build()else{return -1;};
            let Some(duration)=decoder.total_duration()else{return -1;};
            let at=Duration::from_millis(at_ms as u64);
            if duration.is_zero()||duration>Duration::from_secs(12*3600)||at>=duration{return -1;}
            if !at.is_zero()&&decoder.try_seek(at).is_err(){return -1;}
            if s.failed.load(Ordering::Relaxed)||!s.start(decoder,at){return -1;}
            duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_read(
    env:JNIEnv,_obj:JObject,out:JFloatArray)->jint{
    catch_unwind(AssertUnwindSafe(||{
        let Ok(count)=env.get_array_length(&out)else{return -1;};
        if count<=0||count>4096||count%2!=0{return -1;}
        let mut pcm=[0.0f32;4096];
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            let Some(n)=s.read(&mut pcm[..count as usize])else{return -1;};
            if n>0&&env.set_float_array_region(&out,0,&pcm[..n]).is_err(){return -1;}
            n as i32
        })
    })).unwrap_or(-1)
}
#[cfg(test)]
mod tests{
    use super::*;
    use rodio::buffer::SamplesBuffer;
    use std::num::NonZero;
    #[test]fn short_track_drains_original_limiter_once(){
        let mut s=Session::new(48000).unwrap();
        let input=vec![0.25,-0.5,0.125,-0.25];
        assert!(s.start(SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),input.clone()),Duration::ZERO));
        let mut all=Vec::new();let mut out=[0.0;32];
        for _ in 0..20{let n=s.read(&mut out).unwrap();if n==0{break;}all.extend_from_slice(&out[..n]);}
        assert_eq!(all.len(),192+input.len());
        assert!(all[..192].iter().all(|&v|v==0.0));
        assert_eq!(&all[192..],input.as_slice());
        assert_eq!(s.read(&mut out),Some(0));
    }
    #[test]fn failed_or_unstarted_session_cannot_render(){
        let mut s=Session::new(48000).unwrap();assert_eq!(s.read(&mut [0.0;32]),None);
        assert!(s.start(SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),vec![0.1;2048]),Duration::ZERO));
        s.failed.store(true,Ordering::Relaxed);assert_eq!(s.read(&mut [0.0;32]),None);
    }
    #[test]fn local_asset_bounds(){
        use std::io::Write;
        let path=std::env::temp_dir().join(format!("mk-output-{}-{}",std::process::id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        {let mut f=std::fs::OpenOptions::new().create_new(true).write(true).open(&path).unwrap();f.write_all(b"xxabczz").unwrap();}
        let file=File::open(&path).unwrap();let _=std::fs::remove_file(path);
        let mut r=AssetRegion{file,start:2,len:3,pos:0,failed:Arc::new(AtomicBool::new(false))};
        let mut data=Vec::new();r.read_to_end(&mut data).unwrap();assert_eq!(&data,b"abc");
        assert!(r.seek(SeekFrom::End(1)).is_err());assert!(r.seek(SeekFrom::Start(4)).is_err());
        r.seek(SeekFrom::Start(1)).unwrap();let mut b=[0;2];r.read_exact(&mut b).unwrap();assert_eq!(&b,b"bc");
    }
}

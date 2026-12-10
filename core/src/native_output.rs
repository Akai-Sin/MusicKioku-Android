//! Worker-confined JNI transport for the desktop single PCM mixer.
//! No Android UI or MediaSession takeover yet. No network or path opening.
use crate::{desktop_mixer::{DesktopMixer,Normalize},desktop::limiter::LOOKAHEAD_MS};
use jni::{JNIEnv,objects::{JObject,JFloatArray},sys::{jint,jlong,jboolean,jfloat,JNI_TRUE,JNI_FALSE}};
use rodio::Source;
use std::{cell::RefCell,fs::File,io::{self,Read,Seek,SeekFrom},os::{fd::BorrowedFd,unix::fs::FileExt},
    panic::{catch_unwind,AssertUnwindSafe},sync::{Arc,atomic::{AtomicBool,AtomicU64,Ordering}},time::Duration};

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
    drain_frames:usize,failed:Arc<AtomicBool>,clock:Option<Arc<AtomicU64>>,
}
impl Session{
    fn new(rate:u32)->Option<Self>{
        Some(Self{mixer:DesktopMixer::new(rate)?,rate,started:false,eof:false,had_pcm:false,
            drain_frames:0,failed:Arc::new(AtomicBool::new(false)),clock:None})
    }
    fn start<S:Source+Send+'static>(&mut self,source:S,at:Duration)->bool{
        if self.started{return false;}
        self.clock=self.mixer.start(source,at,0,false,false,Normalize::Off,None);
        self.started=self.clock.is_some();
        self.started
    }
    fn set_tempo(&self,speed:f32,keep_pitch:bool,semitones:i32)->bool{
        if !speed.is_finite()||!(0.5..=2.0).contains(&speed)||!(-12..=12).contains(&semitones){return false;}
        self.mixer.speed.set(speed);
        self.mixer.speed.set_keep_pitch(keep_pitch);
        self.mixer.speed.set_pitch(semitones);
        true
    }
    fn position_ms(&self)->Option<u64>{self.clock.as_ref().map(|c|c.load(Ordering::Relaxed))}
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
// All controls run on the same thread as render, never on the UI thread.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_setTempo(
    _env:JNIEnv,_obj:JObject,speed:jfloat,keep_pitch:jboolean,semitones:jint)->jboolean{
    yes(||SESSION.with(|slot|slot.borrow().as_ref().is_some_and(|s|s.set_tempo(speed,keep_pitch!=0,semitones))))
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_positionMs(
    _env:JNIEnv,_obj:JObject)->jlong{
    catch_unwind(AssertUnwindSafe(||SESSION.with(|slot|
        slot.borrow().as_ref().and_then(Session::position_ms).map_or(-1,|ms|ms as i64)
    ))).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_configureDsp(
    env:JNIEnv,_obj:JObject,enabled:jboolean,gains:JFloatArray,no_clip:jboolean,limit:jboolean,
    crossfeed:jint,mono:jboolean,balance:jint,reverb:jint,room:jint)->jboolean{
    yes(||{
        if env.get_array_length(&gains).ok()!=Some(10){return false;}
        let mut bands=[0.0f32;10];
        if env.get_float_array_region(&gains,0,&mut bands).is_err(){return false;}
        SESSION.with(|slot|{
            let slot=slot.borrow();
            let Some(s)=slot.as_ref()else{return false;};
            s.mixer.dsp().configure(enabled!=0,&bands,no_clip!=0,limit!=0,crossfeed,mono!=0,balance,reverb,room);
            true
        })
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_setSpectrum(
    _env:JNIEnv,_obj:JObject,on:jboolean)->jboolean{
    yes(||SESSION.with(|slot|{
        let mut slot=slot.borrow_mut();
        let Some(s)=slot.as_mut()else{return false;};
        s.mixer.dsp_mut().set_spectrum(on!=0);true
    }))
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_readSpectrum(
    env:JNIEnv,_obj:JObject,out:JFloatArray)->jboolean{
    yes(||{
        if env.get_array_length(&out).ok()!=Some(crate::desktop::spectrum::BARS as i32){return false;}
        SESSION.with(|slot|{
            let slot=slot.borrow();
            let Some(s)=slot.as_ref()else{return false;};
            env.set_float_array_region(&out,0,&s.mixer.dsp().spectrum_values()).is_ok()
        })
    })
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
    #[test]fn native_tempo_control_and_song_clock(){
        let mut s=Session::new(48000).unwrap();
        assert_eq!(s.position_ms(),None);
        assert!(!s.set_tempo(f32::NAN,true,0));
        assert!(!s.set_tempo(2.1,true,0));
        assert!(!s.set_tempo(1.0,true,13));
        assert!(s.set_tempo(1.5,true,3));
        assert_eq!(s.mixer.speed.get(),1.5);
        assert!(s.mixer.speed.keeps_pitch());
        assert_eq!(s.mixer.speed.pitch(),crate::desktop::tempo::pitch_ratio(3));
        assert!(s.start(SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),vec![0.1;96000]),Duration::from_secs(5)));
        assert_eq!(s.position_ms(),Some(5000));
        let mut out=[0.0;4096];
        assert_eq!(s.read(&mut out),Some(out.len()));
        let before=s.position_ms().unwrap();
        assert!(before>5000);
        assert!(s.set_tempo(0.75,false,-2));
        assert!(!s.mixer.speed.keeps_pitch());
        assert_eq!(s.read(&mut out),Some(out.len()));
        assert!(s.position_ms().unwrap()>=before);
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

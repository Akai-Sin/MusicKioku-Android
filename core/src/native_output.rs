//! Worker-confined JNI transport for the desktop single PCM mixer.
//! No Android UI or MediaSession takeover yet. No network or path opening.
use crate::{desktop_mixer::{DesktopMixer,Normalize},desktop::limiter::LOOKAHEAD_MS};
use jni::{JNIEnv,objects::{JObject,JFloatArray,JDoubleArray},sys::{jint,jlong,jboolean,jfloat,JNI_TRUE,JNI_FALSE}};
use rodio::Source;
use std::{cell::RefCell,fs::File,io::{self,Read,Seek,SeekFrom},os::{fd::BorrowedFd,unix::fs::FileExt},
    panic::{catch_unwind,AssertUnwindSafe},sync::{Arc,Mutex,OnceLock,atomic::{AtomicBool,AtomicU64,Ordering}},time::Duration};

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
// At most one next source. Its descriptor and error state are independent
// until handoff, so a failed/cancelled preparation cannot poison the current song.
struct NextSource{
    source:Box<dyn Source+Send>,
    at:Duration,
    failed:Arc<AtomicBool>,
    fade_ms:u32,
    automix:bool,
    hold:bool,
    trigger_ms:u64,
}
// Exactly one speculative decoder may be prepared independently of the
// output worker. A discarded in-flight reservation remains occupied until
// opening finishes; closing the corresponding range handle wakes its I/O.
struct PreparedRange{
    next:NextSource,
    duration:Duration,
}
struct RangeStage{
    handle:i64,
    discarded:bool,
    ready:Option<PreparedRange>,
}
#[derive(Default)]
struct RangeStageSlot(Option<RangeStage>);
impl RangeStageSlot{
    fn reserve(&mut self,handle:i64)->bool{
        if handle<=0||self.0.is_some(){return false;}
        self.0=Some(RangeStage{handle,discarded:false,ready:None});true
    }
    fn finish(&mut self,handle:i64,prepared:Option<PreparedRange>)->bool{
        let Some(stage)=self.0.as_mut()else{return false;};
        if stage.handle!=handle||stage.ready.is_some(){return false;}
        if stage.discarded||prepared.is_none(){self.0=None;return false;}
        stage.ready=prepared;true
    }
    fn discard(&mut self,handle:i64)->Option<PreparedRange>{
        let stage=self.0.as_mut()?;
        if stage.handle!=handle{return None;}
        if stage.ready.is_some(){return self.0.take()?.ready;}
        stage.discarded=true;None
    }
    fn take(&mut self,handle:i64)->Option<PreparedRange>{
        let stage=self.0.as_ref()?;
        if stage.handle!=handle||stage.discarded||stage.ready.is_none(){return None;}
        self.0.take()?.ready
    }
}
fn range_stage()->&'static Mutex<RangeStageSlot>{
    static STAGE:OnceLock<Mutex<RangeStageSlot>>=OnceLock::new();
    STAGE.get_or_init(||Mutex::new(RangeStageSlot::default()))
}
struct Session{
    mixer:DesktopMixer,rate:u32,started:bool,eof:bool,had_pcm:bool,
    drain_frames:usize,failed:Arc<AtomicBool>,clock:Option<Arc<AtomicU64>>,
    outgoing_failed:Option<Arc<AtomicBool>>,next:Option<NextSource>,source_ended:bool,
    generation:u64,rendered_frames:u64,transition_frame:u64,overlap_until:u64,
}
impl Session{
    fn new(rate:u32)->Option<Self>{
        Some(Self{mixer:DesktopMixer::new(rate)?,rate,started:false,eof:false,had_pcm:false,
            drain_frames:0,failed:Arc::new(AtomicBool::new(false)),clock:None,
            outgoing_failed:None,next:None,source_ended:false,generation:0,rendered_frames:0,transition_frame:0,overlap_until:0})
    }
    fn start<S:Source+Send+'static>(&mut self,source:S,at:Duration)->bool{
        if self.started{return false;}
        self.clock=self.mixer.start(source,at,0,false,false,Normalize::Off,None);
        self.started=self.clock.is_some();
        if self.started{self.generation=1;}
        self.started
    }
    // Replacement seek is transactional with respect to source preparation:
    // the old decoder/queue is unchanged if opening or format validation fails.
    fn replace_for_seek<S:Source+Send+'static>(&mut self,expected:u64,source:S,at:Duration,
        failed:Arc<AtomicBool>,playing:bool)->bool{
        if !self.started||self.eof||self.source_ended||self.generation!=expected||
            failed.load(Ordering::Relaxed){return false;}
        let Some(clock)=self.mixer.replace_for_seek(source,at,playing,Normalize::Off,None)else{return false;};
        self.next=None;
        self.outgoing_failed=if playing{Some(self.failed.clone())}else{None};
        self.failed=failed;self.clock=Some(clock);
        self.generation+=1;self.transition_frame=self.rendered_frames;
        self.overlap_until=self.rendered_frames+if playing{self.rate as u64*10/1000}else{0};
        true
    }
    /// Commit only after a new decoder is available. Return whether old sink
    /// PCM may be retained. Keep at most two native sources (older fade ends).
    fn replace_for_manual<S:Source+Send+'static>(&mut self,expected:u64,source:S,at:Duration,
        failed:Arc<AtomicBool>,playing:bool,fade_ms:u32,automix:bool,hold:bool,force_quick:bool)->Option<bool>{
        if !self.started||self.generation!=expected||failed.load(Ordering::Relaxed)||
            fade_ms>12000||(fade_ms!=0&&fade_ms<40){return None;}
        let available=!self.eof&&!self.source_ended;
        let quick=playing&&available&&(force_quick||self.rendered_frames<self.overlap_until);
        let fade=if !playing||!available{0}else if quick{40}else{fade_ms};
        let clock=self.mixer.manual_start(source,at,fade,automix&&!quick,hold&&!quick,quick)?;
        self.next=None;
        self.outgoing_failed=if fade>0{Some(self.failed.clone())}else{None};
        self.failed=failed;self.clock=Some(clock);
        self.eof=false;self.source_ended=false;self.drain_frames=0;
        self.generation+=1;self.transition_frame=self.rendered_frames;
        self.overlap_until=self.rendered_frames+self.rate as u64*fade as u64/1000;
        Some(fade>0&&!quick)
    }
    fn set_tempo(&self,speed:f32,keep_pitch:bool,semitones:i32)->bool{
        if !speed.is_finite()||!(0.5..=2.0).contains(&speed)||!(-12..=12).contains(&semitones){return false;}
        self.mixer.speed.set(speed);
        self.mixer.speed.set_keep_pitch(keep_pitch);
        self.mixer.speed.set_pitch(semitones);
        true
    }
    fn set_hush(&self,on:bool){self.mixer.hush(on,false);}
    fn position_ms(&self)->Option<u64>{self.clock.as_ref().map(|c|c.load(Ordering::Relaxed))}
    fn failed(&self)->bool{
        self.failed.load(Ordering::Relaxed)||
            self.outgoing_failed.as_ref().is_some_and(|f|f.load(Ordering::Relaxed))
    }
    fn queue_next(&mut self,expected:u64,next:NextSource)->bool{
        if !self.started||self.eof||self.source_ended||self.generation!=expected||
            next.failed.load(Ordering::Relaxed)||next.fade_ms>12000||
            (next.fade_ms!=0&&next.fade_ms<40)||
            !(1..=8).contains(&next.source.channels().get())||
            !(8000..=192000).contains(&next.source.sample_rate().get()){return false;}
        self.next=Some(next);true
    }
    fn clear_next(&mut self,expected:u64)->bool{
        if self.generation!=expected{return false;}
        self.next=None;true
    }
    fn activate_next(&mut self,at_eof:bool)->bool{
        let Some(next)=self.next.take()else{return false;};
        if next.failed.load(Ordering::Relaxed){return false;}
        // A late transition at EOF must not fade in from silence.
        let fade=if at_eof{0}else{next.fade_ms};
        let Some(clock)=self.mixer.start(next.source,next.at,fade,next.automix,next.hold,Normalize::Off,None)
            else{return false;};
        self.outgoing_failed=if fade>0{Some(self.failed.clone())}else{None};
        self.failed=next.failed;
        self.clock=Some(clock);self.source_ended=false;self.generation+=1;
        self.transition_frame=self.rendered_frames;
        self.overlap_until=self.rendered_frames+self.rate as u64*fade as u64/1000;
        true
    }
    fn read(&mut self,out:&mut [f32])->Option<usize>{
        if !self.started||out.is_empty()||out.len()%2!=0||self.failed(){return None;}
        if !self.eof{
            // Begin a scheduled overlap only at an output block boundary.
            // The caller computes the trigger/cue from the original PC analysis.
            if !self.source_ended&&self.next.as_ref().is_some_and(|n|
                n.fade_ms>0&&self.position_ms().is_some_and(|ms|ms>=n.trigger_ms)){
                if !self.activate_next(false){return None;}
            }
            loop{
                if self.source_ended{
                    if self.next.is_some(){
                        if !self.activate_next(true){return None;}
                    }else{
                        self.eof=true;
                        if self.had_pcm{self.drain_frames=(self.rate as usize*LOOKAHEAD_MS as usize/1000).max(2);}
                        break;
                    }
                }
                let n=self.mixer.render(out);
                if self.failed(){return None;}
                self.had_pcm|=n>0;
                self.rendered_frames+=n as u64/2;
                if n<out.len(){self.source_ended=true;}
                // Never mix different song-clock generations in one JNI block.
                // If the last block was short, the next read starts the next
                // source on the very next stereo frame without a limiter flush.
                if n>0{return Some(n);}
                if self.next.is_none(){continue;}
                // An empty queued source is an error, rather than an endless loop.
                if !self.activate_next(true){return None;}
                let n=self.mixer.render(out);
                if self.failed()||n==0{return None;}
                self.had_pcm=true;self.rendered_frames+=n as u64/2;
                if n<out.len(){self.source_ended=true;}
                return Some(n);
            }
        }
        let n=self.drain_frames.min(out.len()/2);
        self.mixer.drain_limiter(&mut out[..n*2]);
        self.drain_frames-=n;
        self.rendered_frames+=n as u64;
        Some(n*2)
    }
}
// Raw decoder transport for the PC-style no-processing path. Unlike the DSP
// session this does not pass through Tempo, Rodio's format-converting mixer,
// Meter, EQ, reverb, stereo or limiter. Only decoded float stereo is supported.
// Android hardware bit-perfect output is a separate, unverified property.
struct RawSession{
    source:Box<dyn Source+Send>,rate:u32,at:Duration,duration:Duration,
    frames:u64,eof:bool,failed:Arc<AtomicBool>,
}
impl RawSession{
    fn new<S:Source+Send+'static>(source:S,at:Duration,duration:Duration,failed:Arc<AtomicBool>)->Option<Self>{
        let rate=source.sample_rate().get();
        if source.channels().get()!=2||!(8000..=192000).contains(&rate)||at>=duration||
            failed.load(Ordering::Relaxed){return None;}
        Some(Self{source:Box::new(source),rate,at,duration,frames:0,eof:false,failed})
    }
    fn format_matches(&self)->bool{
        self.source.channels().get()==2&&self.source.sample_rate().get()==self.rate
    }
    fn read(&mut self,out:&mut [f32])->Option<usize>{
        if out.is_empty()||out.len()%2!=0||self.failed.load(Ordering::Relaxed){return None;}
        if self.eof{return Some(0);}
        let mut count=0;
        for pair in out.chunks_exact_mut(2){
            if !self.format_matches(){return None;}
            let Some(left)=self.source.next()else{self.eof=true;break;};
            if !self.format_matches(){return None;}
            let right=self.source.next()?;
            if !self.format_matches()||!left.is_finite()||!right.is_finite(){return None;}
            // No scaling, clamping, dither, latency padding or channel conversion.
            pair.copy_from_slice(&[left,right]);count+=2;
        }
        if self.failed.load(Ordering::Relaxed){return None;}
        self.frames+=count as u64/2;
        Some(count)
    }
    fn position_ms(&self)->u64{
        (self.at.as_millis() as u64+self.frames.saturating_mul(1000)/self.rate as u64)
            .min(self.duration.as_millis() as u64)
    }
}
thread_local!{
    static SESSION:RefCell<Option<Session>>=const{RefCell::new(None)};
    static RAW_SESSION:RefCell<Option<RawSession>>=const{RefCell::new(None)};
}
fn yes(f:impl FnOnce()->bool)->jboolean{
    if catch_unwind(AssertUnwindSafe(f)).unwrap_or(false){JNI_TRUE}else{JNI_FALSE}
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_create(_env:JNIEnv,_obj:JObject,rate:jint)->jboolean{
    yes(||SESSION.with(|slot|{
        let mut slot=slot.borrow_mut();
        if slot.is_some()||RAW_SESSION.with(|raw|raw.borrow().is_some()){return false;}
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
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if s.started{return -1;}
            let Some((decoder,at,duration))=open_local(fd,start,len,at_ms,s.failed.clone())else{return -1;};
            if !s.start(decoder,at){return -1;}
            duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
// Internal range source entry point. Caller owns the HTTPS session and
// must close its handle to wake a blocked decoder on cancellation.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_startRangeFlac(
    _env:JNIEnv,_obj:JObject,handle:jlong,at_ms:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if handle<=0||at_ms<0{return -1;}
        let Some(shared)=crate::range_jni::get(handle)else{return -1;};
        // Registry lock has been released before any read that may block.
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if s.started{return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Some((decoder,at,duration))=crate::stream_decoder::open_flac(shared,at_ms as u64,failed.clone())else{return -1;};
            if !s.start(decoder,at){return -1;}
            s.failed=failed;
            duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_startOnline(
    env:JNIEnv,_obj:JObject,handle:jlong,format:jint,starts:JDoubleArray,duration_ms:jlong,at_ms:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        use crate::stream::Format;
        let format = match format { 1=>Format::DashFlac, 2=>Format::Hls, 3=>Format::Opus, _=>return -1 };
        if handle<=0||duration_ms<0||at_ms<0{return -1;}
        let Some(shared)=crate::range_jni::get(handle)else{return -1;};
        let Ok(count)=env.get_array_length(&starts)else{return -1;};
        if count>8192{return -1;}
        let mut timeline=vec![0.0; count as usize];
        if env.get_double_array_region(&starts,0,&mut timeline).is_err(){return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if s.started{return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Ok(source)=crate::stream::open(shared,format,timeline,duration_ms as u64,at_ms as u64,failed.clone())else{return -1;};
            let Some(duration)=source.total_duration()else{return -1;};
            if !s.start(source,Duration::from_millis(at_ms as u64)){return -1;}
            s.failed=failed;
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
// Same bounded SAF descriptor path as startLocal, with an independent error flag.
fn open_local(fd:jint,start:jlong,len:jlong,at_ms:jlong,failed:Arc<AtomicBool>)
    ->Option<(rodio::Decoder<AssetRegion>,Duration,Duration)>{
    if fd<0||start<0||len<=0||at_ms<0{return None;}
    let owned=(unsafe{BorrowedFd::borrow_raw(fd)}).try_clone_to_owned().ok()?;
    let file=File::from(owned);
    let meta=file.metadata().ok()?;
    let (start,len)=(start as u64,len as u64);
    if !meta.is_file()||start.checked_add(len)?>meta.len(){return None;}
    let reader=AssetRegion{file,start,len,pos:0,failed:failed.clone()};
    let mut decoder=rodio::Decoder::builder().with_data(reader).with_byte_len(len)
        .with_seekable(true).with_gapless(true).build().ok()?;
    let duration=decoder.total_duration()?;
    let at=Duration::from_millis(at_ms as u64);
    if duration.is_zero()||duration>Duration::from_secs(12*3600)||at>=duration{return None;}
    if !at.is_zero(){decoder.try_seek(at).ok()?;}
    if failed.load(Ordering::Relaxed){return None;}
    Some((decoder,at,duration))
}
// Same checked descriptor opener as the normal transport. The owner must
// query sampleRate and configure a matching sink before calling read.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRawTransport_openLocal(
    _env:JNIEnv,_obj:JObject,fd:jint,start:jlong,len:jlong,at_ms:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if SESSION.with(|s|s.borrow().is_some()){return -1;}
        RAW_SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            if slot.is_some(){return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Some((decoder,at,duration))=open_local(fd,start,len,at_ms,failed.clone())else{return -1;};
            let Some(raw)=RawSession::new(decoder,at,duration,failed)else{return -1;};
            *slot=Some(raw);duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRawTransport_sampleRate(
    _env:JNIEnv,_obj:JObject)->jint{
    catch_unwind(AssertUnwindSafe(||RAW_SESSION.with(|s|
        s.borrow().as_ref().map_or(-1,|r|r.rate as i32)))).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRawTransport_positionMs(
    _env:JNIEnv,_obj:JObject)->jlong{
    catch_unwind(AssertUnwindSafe(||RAW_SESSION.with(|s|
        s.borrow().as_ref().map_or(-1,|r|r.position_ms() as i64)))).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRawTransport_read(
    env:JNIEnv,_obj:JObject,out:JFloatArray)->jint{
    catch_unwind(AssertUnwindSafe(||{
        let Ok(count)=env.get_array_length(&out)else{return -1;};
        if count<=0||count>4096||count%2!=0{return -1;}
        let mut pcm=[0.0f32;4096];
        RAW_SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(raw)=slot.as_mut()else{return -1;};
            let Some(n)=raw.read(&mut pcm[..count as usize])else{return -1;};
            if n>0&&env.set_float_array_region(&out,0,&pcm[..n]).is_err(){return -1;}
            n as i32
        })
    })).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRawTransport_close(_env:JNIEnv,_obj:JObject){
    let _=catch_unwind(AssertUnwindSafe(||RAW_SESSION.with(|s|{s.borrow_mut().take();})));
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_prepareNextLocal(
    _env:JNIEnv,_obj:JObject,expected:jlong,fd:jint,start:jlong,len:jlong,at_ms:jlong,
    fade_ms:jint,automix:jboolean,hold:jboolean,trigger_ms:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if expected<=0||trigger_ms<0||!(0..=12000).contains(&fade_ms)||
            (fade_ms>0&&fade_ms<40){return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if !s.started||s.eof||s.source_ended||s.generation!=expected as u64{return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Some((decoder,at,duration))=open_local(fd,start,len,at_ms,failed.clone())else{return -1;};
            let next=NextSource{source:Box::new(decoder),at,failed,fade_ms:fade_ms as u32,
                automix:automix!=0,hold:hold!=0,trigger_ms:trigger_ms as u64};
            if !s.queue_next(expected as u64,next){return -1;}
            duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
// Open the next FLAC on a preparation worker, not the AudioTrack worker.
// No registry or staging mutex is held during network-backed decoder I/O.
// Caller must retain and cancel the speculative HTTP owner independently.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_stageNextRangeFlac(
    _env:JNIEnv,_obj:JObject,handle:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if handle<=0{return -1;}
        let Some(shared)=crate::range_jni::get(handle)else{return -1;};
        if !shared.head_ready(){return -1;}
        if !range_stage().lock().unwrap().reserve(handle){return -1;}
        // Catch decoder panics locally so a failed open cannot strand a
        // reservation and permanently block subsequent preparation.
        let prepared=catch_unwind(AssertUnwindSafe(||{
            let failed=Arc::new(AtomicBool::new(false));
            let (decoder,at,duration)=crate::stream_decoder::open_flac(shared.clone(),0,failed.clone())?;
            Some(PreparedRange{next:NextSource{source:Box::new(decoder),at,failed,
                fade_ms:0,automix:false,hold:false,trigger_ms:0},duration})
        })).ok().flatten();
        let duration=prepared.as_ref().map_or(-1,|p|p.duration.as_millis() as i64);
        let prepared=prepared.filter(|_|shared.is_alive());
        if range_stage().lock().unwrap().finish(handle,prepared){duration}else{-1}
    })).unwrap_or(-1)
}
// Non-blocking handoff on the output worker. Validate the current mixer
// generation before consuming the stage; no decoder open or seek here.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_adoptNextRangeFlac(
    _env:JNIEnv,_obj:JObject,expected:jlong,handle:jlong)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if expected<=0||handle<=0{return -1;}
        let Some(shared)=crate::range_jni::get(handle)else{return -1;};
        if !shared.is_alive(){return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if !s.started||s.eof||s.source_ended||s.generation!=expected as u64||s.next.is_some(){return -1;}
            let Some(prepared)=range_stage().lock().unwrap().take(handle)else{return -1;};
            if !shared.is_alive(){return -1;}
            if !s.queue_next(expected as u64,prepared.next){return -1;}
            prepared.duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
// Discard only the named reservation. The caller also closes the HTTP owner
// when discarding; dropping a staged decoder must not close the active song.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_discardNextRangeFlac(
    _env:JNIEnv,_obj:JObject,handle:jlong){
    let _=catch_unwind(AssertUnwindSafe(||{
        let discarded=range_stage().lock().unwrap().discard(handle);
        drop(discarded);
    }));
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_clearNext(
    _env:JNIEnv,_obj:JObject,expected:jlong)->jboolean{
    yes(||expected>0&&SESSION.with(|slot|slot.borrow_mut().as_mut().is_some_and(|s|s.clear_next(expected as u64))))
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_generation(
    _env:JNIEnv,_obj:JObject)->jlong{
    catch_unwind(AssertUnwindSafe(||SESSION.with(|slot|slot.borrow().as_ref().map_or(-1,|s|s.generation as i64)))).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_transitionFrame(
    _env:JNIEnv,_obj:JObject)->jlong{
    catch_unwind(AssertUnwindSafe(||SESSION.with(|slot|slot.borrow().as_ref().map_or(-1,|s|s.transition_frame as i64)))).unwrap_or(-1)
}

// Prepare a replacement decoder on the worker. The caller must arrange
// sink flush/rebase and generation-aware clock reset before using this API.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_replaceSeekLocal(
    _env:JNIEnv,_obj:JObject,expected:jlong,fd:jint,start:jlong,len:jlong,at_ms:jlong,playing:jboolean)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if expected<=0{return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if s.generation!=expected as u64||!s.started||s.eof||s.source_ended{return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Some((decoder,at,duration))=open_local(fd,start,len,at_ms,failed.clone())else{return -1;};
            if !s.replace_for_seek(expected as u64,decoder,at,failed,playing!=0){return -1;}
            duration.as_millis() as i64
        })
    })).unwrap_or(-1)
}
// Positive result packs duration_ms * 2 + retain-buffer flag; -1 is failure.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_replaceManualLocal(
    _env:JNIEnv,_obj:JObject,expected:jlong,fd:jint,start:jlong,len:jlong,at_ms:jlong,
    playing:jboolean,fade_ms:jint,automix:jboolean,hold:jboolean,force_quick:jboolean)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        if expected<=0||!(0..=12000).contains(&fade_ms)||(fade_ms>0&&fade_ms<40){return -1;}
        SESSION.with(|slot|{
            let mut slot=slot.borrow_mut();
            let Some(s)=slot.as_mut()else{return -1;};
            if !s.started||s.generation!=expected as u64{return -1;}
            let failed=Arc::new(AtomicBool::new(false));
            let Some((decoder,at,duration))=open_local(fd,start,len,at_ms,failed.clone())else{return -1;};
            let Some(keep)=s.replace_for_manual(expected as u64,decoder,at,failed,playing!=0,
                fade_ms as u32,automix!=0,hold!=0,force_quick!=0)else{return -1;};
            duration.as_millis() as i64*2+if keep{1}else{0}
        })
    })).unwrap_or(-1)
}
// All controls run on the same thread as render, never on the UI thread.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeMixerTransport_setHush(
    _env:JNIEnv,_obj:JObject,on:jboolean)->jboolean{
    yes(||SESSION.with(|slot|{
        let slot=slot.borrow();let Some(s)=slot.as_ref()else{return false;};
        s.set_hush(on!=0);true
    }))
}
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
    #[test]fn raw_decoder_preserves_float_bits_and_has_no_limiter_delay(){
        let samples=vec![0.25,-0.0,-0.5,0.125,0.9999999,-1.0];
        let src=SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(44100).unwrap(),samples.clone());
        let mut raw=RawSession::new(src,Duration::ZERO,Duration::from_secs(1),Arc::new(AtomicBool::new(false))).unwrap();
        assert_eq!(raw.rate,44100);
        let mut out=[42.0;4];
        assert_eq!(raw.read(&mut out),Some(4));
        for (a,b) in out.iter().zip(&samples[..4]){assert_eq!(a.to_bits(),b.to_bits());}
        assert_eq!(raw.read(&mut out),Some(2));
        for (a,b) in out[..2].iter().zip(&samples[4..]){assert_eq!(a.to_bits(),b.to_bits());}
        assert_eq!(raw.read(&mut out),Some(0));
        assert_eq!(raw.frames,3);
    }
    #[test]fn raw_decoder_format_validation_and_clock(){
        let flag=Arc::new(AtomicBool::new(false));
        let mono=SamplesBuffer::new(NonZero::new(1).unwrap(),NonZero::new(48000).unwrap(),vec![0.1;48]);
        assert!(RawSession::new(mono,Duration::ZERO,Duration::from_secs(1),flag.clone()).is_none());
        let high=SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(384000).unwrap(),vec![0.1;48]);
        assert!(RawSession::new(high,Duration::ZERO,Duration::from_secs(1),flag.clone()).is_none());
        let mut raw=RawSession::new(source(vec![0.125;960]),Duration::from_millis(200),
            Duration::from_secs(1),flag.clone()).unwrap();
        assert_eq!(raw.read(&mut [0.0;3]),None);
        assert_eq!(raw.read(&mut [0.0;960]),Some(960));
        assert_eq!(raw.position_ms(),210);
        flag.store(true,Ordering::Relaxed);
        assert_eq!(raw.read(&mut [0.0;2]),None);
    }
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
    fn source(values:Vec<f32>)->SamplesBuffer{
        SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),values)
    }
    fn next(values:Vec<f32>,fade_ms:u32,trigger_ms:u64)->NextSource{
        NextSource{source:Box::new(source(values)),at:Duration::ZERO,
            failed:Arc::new(AtomicBool::new(false)),fade_ms,automix:false,hold:false,trigger_ms}
    }
    fn staged(values:Vec<f32>)->PreparedRange{
        PreparedRange{next:next(values,0,0),duration:Duration::from_millis(100)}
    }
    #[test]fn speculative_range_slot_is_exclusive_and_rejects_stale_handles(){
        let mut slot=RangeStageSlot::default();
        assert!(!slot.reserve(0));
        assert!(slot.reserve(10));
        assert!(!slot.reserve(11));
        assert!(slot.take(10).is_none());
        assert!(!slot.finish(11,Some(staged(vec![0.1;4]))));
        assert!(slot.finish(10,Some(staged(vec![0.1;4]))));
        assert!(slot.take(11).is_none());
        assert!(slot.discard(11).is_none());
        let prepared=slot.take(10).unwrap();
        assert_eq!(prepared.duration,Duration::from_millis(100));
        assert!(slot.take(10).is_none());
        assert!(slot.reserve(11));
        assert!(!slot.finish(11,None));
        assert!(slot.reserve(12));
        assert!(slot.finish(12,Some(staged(vec![0.1;4]))));
        assert!(slot.discard(12).is_some());
        assert!(slot.reserve(13));
    }
    #[test]fn speculative_discard_during_open_rejects_late_completion(){
        let mut slot=RangeStageSlot::default();
        assert!(slot.reserve(20));
        assert!(slot.discard(20).is_none());
        assert!(!slot.reserve(21));
        assert!(!slot.finish(20,Some(staged(vec![0.2;4]))));
        assert!(slot.reserve(21));
        assert!(!slot.finish(20,Some(staged(vec![0.2;4]))));
        assert!(slot.finish(21,Some(staged(vec![0.3;4]))));
        assert!(slot.take(21).is_some());
    }
    #[test]fn staged_next_source_can_enter_existing_mixer_generation(){
        let mut s=Session::new(48000).unwrap();
        let a=vec![0.25,-0.25,0.125,-0.125];
        let b=vec![-0.5,0.5,-0.375,0.375];
        assert!(s.start(source(a.clone()),Duration::ZERO));
        let mut slot=RangeStageSlot::default();
        assert!(slot.reserve(30));
        assert!(slot.finish(30,Some(staged(b.clone()))));
        let prepared=slot.take(30).unwrap();
        assert!(s.queue_next(1,prepared.next));
        let mut out=[0.0;32];let mut all=Vec::new();
        for _ in 0..20{
            let n=s.read(&mut out).unwrap();
            if n==0{break;}
            all.extend_from_slice(&out[..n]);
        }
        assert_eq!(s.generation,2);
        assert_eq!(all.len(),192+a.len()+b.len());
        assert_eq!(&all[192..192+a.len()],a.as_slice());
        assert_eq!(&all[192+a.len()..],b.as_slice());
    }
    #[test]fn gapless_retains_dsp_and_single_limiter_delay(){
        let mut s=Session::new(48000).unwrap();
        let a=vec![0.25,-0.25,0.125,-0.125];
        let b=vec![-0.5,0.5,-0.375,0.375];
        assert!(s.start(source(a.clone()),Duration::ZERO));
        assert!(s.queue_next(1,next(b.clone(),0,0)));
        let mut out=[0.0;32];let mut all=Vec::new();
        let n=s.read(&mut out).unwrap();assert_eq!(n,a.len());assert_eq!(s.generation,1);
        all.extend_from_slice(&out[..n]);
        let n=s.read(&mut out).unwrap();assert_eq!(n,b.len());assert_eq!(s.generation,2);
        assert_eq!(s.transition_frame,2);
        all.extend_from_slice(&out[..n]);
        for _ in 0..20{let n=s.read(&mut out).unwrap();if n==0{break;}all.extend_from_slice(&out[..n]);}
        let expected=[vec![0.0;192],a,b].concat();
        assert_eq!(all,expected);
        assert_eq!(s.read(&mut out),Some(0));
    }
    #[test]fn queued_source_generation_and_cancel(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.2;4096]),Duration::ZERO));
        assert!(!s.queue_next(2,next(vec![0.3;4096],0,0)));
        let bad=next(vec![0.3;4096],0,0);
        bad.failed.store(true,Ordering::Relaxed);
        assert!(!s.queue_next(1,bad));
        assert!(s.queue_next(1,next(vec![0.3;4096],0,0)));
        assert!(!s.clear_next(2));
        assert!(s.next.is_some());
        assert!(s.clear_next(1));
        assert!(s.next.is_none());
        let mut out=[0.0;4096];
        assert_eq!(s.read(&mut out),Some(4096));
        assert_eq!(s.generation,1);
        assert_eq!(s.read(&mut out),Some(192));
        assert_eq!(s.read(&mut out),Some(0));
    }
    #[test]fn scheduled_crossfade_uses_same_pcm_mixer(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.2;192000]),Duration::ZERO));
        let mut warm=[0.0;9600];
        assert_eq!(s.read(&mut warm),Some(warm.len()));
        let trigger=s.position_ms().unwrap();
        assert!(s.queue_next(1,next(vec![0.6;192000],1000,trigger)));
        let mut overlap=vec![0.0;120000];
        assert_eq!(s.read(&mut overlap),Some(120000));
        assert_eq!(s.generation,2);
        assert_eq!(s.transition_frame,4800);
        assert!((overlap[48192]-0.4).abs()<0.003);
        assert!((overlap[119999]-0.6).abs()<1e-5);
    }
    #[test]fn manual_crossfade_and_quick_skip_share_one_mixer(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.1;192000]),Duration::ZERO));
        let mut out=vec![0.0;9600];assert_eq!(s.read(&mut out),Some(9600));
        let fresh=||Arc::new(AtomicBool::new(false));
        assert!(s.queue_next(1,next(vec![0.3;192000],0,0)));
        assert_eq!(s.replace_for_manual(2,source(vec![0.2;192000]),Duration::ZERO,fresh(),true,1000,false,false,false),None);
        assert!(s.next.is_some());assert_eq!(s.generation,1);
        assert_eq!(s.replace_for_manual(1,source(vec![0.2;192000]),Duration::ZERO,fresh(),true,1000,false,false,false),Some(true));
        assert!(s.next.is_none());assert_eq!(s.generation,2);
        assert_eq!(s.read(&mut out),Some(9600));
        assert_eq!(s.replace_for_manual(2,source(vec![0.4;192000]),Duration::ZERO,fresh(),true,1000,false,false,false),Some(false));
        assert_eq!(s.generation,3);
        assert_eq!(s.read(&mut out),Some(9600));
        assert!(out[400]>=0.399);
        assert!((out[9599]-0.4).abs()<0.001);
    }
    #[test]fn manual_paused_and_disabled_fade_do_not_overlap(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.1;192000]),Duration::ZERO));
        let mut out=vec![0.0;4096];assert_eq!(s.read(&mut out),Some(4096));
        let fresh=||Arc::new(AtomicBool::new(false));
        assert_eq!(s.replace_for_manual(1,source(vec![0.25;192000]),Duration::ZERO,fresh(),false,6000,true,true,false),Some(false));
        assert_eq!(s.read(&mut out),Some(4096));assert!((out[4095]-0.25).abs()<0.001);
        assert_eq!(s.replace_for_manual(2,source(vec![0.5;192000]),Duration::ZERO,fresh(),true,0,false,false,false),Some(false));
        assert_eq!(s.read(&mut out),Some(4096));assert!((out[4095]-0.5).abs()<0.001);
    }
    #[test]fn replacement_seek_cancels_next_only_on_success(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.2;192000]),Duration::ZERO));
        assert!(s.queue_next(1,next(vec![0.3;192000],0,0)));
        let mut out=[0.0;4096];assert_eq!(s.read(&mut out),Some(4096));
        let flag=Arc::new(AtomicBool::new(false));
        assert!(!s.replace_for_seek(2,source(vec![0.4;192000]),Duration::from_millis(500),flag.clone(),true));
        assert!(s.next.is_some());assert_eq!(s.generation,1);
        assert!(s.replace_for_seek(1,source(vec![0.4;192000]),Duration::from_millis(500),flag,true));
        assert!(s.next.is_none());assert_eq!(s.generation,2);assert_eq!(s.transition_frame,2048);
        assert_eq!(s.position_ms(),Some(500));
        assert_eq!(s.read(&mut out),Some(4096));
        assert!((out[4095]-0.4).abs()<0.002);
    }
    #[test]fn pause_resume_uses_desktop_meter_ramp(){
        let mut s=Session::new(48000).unwrap();
        assert!(s.start(source(vec![0.25;192000]),Duration::ZERO));
        let mut warm=vec![0.0;9600];assert_eq!(s.read(&mut warm),Some(9600));
        s.set_hush(true);
        let mut fade=vec![0.0;24960];assert_eq!(s.read(&mut fade),Some(24960));
        assert!((fade[0]-0.25).abs()<0.001);
        assert!((fade[9792]-0.125).abs()<0.003);
        assert!(fade[24958].abs()<0.001);
        s.set_hush(false);
        assert_eq!(s.read(&mut fade),Some(24960));
        assert!(fade[0].abs()<0.001);
        assert!((fade[9792]-0.125).abs()<0.003);
        assert!((fade[24958]-0.25).abs()<0.001);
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

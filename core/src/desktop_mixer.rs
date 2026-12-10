//! Portable portion of PC src/audio.rs at b5ed57c3ec39a1772886c4705c46daccf5cfff2d.
//! Ramp and Normalize definitions below retain the original source. Platform
//! adapter: transport and device lifecycle are deliberately not part of this module.
use std::{num::NonZero, sync::{Arc,atomic::{AtomicU32,AtomicU64,AtomicBool,Ordering}}, time::Duration};
use rodio::{Source, mixer::{Mixer,MixerSource}};
use crate::desktop::tempo::{Speed,Tempo};
use crate::desktop_dsp::DesktopDsp;

#[derive(Clone, Copy)]
enum Ramp {
    In { at: u32, len: u32, automix: bool },
    /// Down from `from` (a fade-in may have been cut short) to silence, then the source
    /// ends. Held at `from` for the first `hold` samples.
    Out { from: f32, at: u32, len: u32, hold: u32, automix: bool },
}

impl Ramp {
    fn progress(self) -> f32 {
        match self {
            Ramp::In { at, len, .. } => (at as f32 / len.max(1) as f32).clamp(0.0, 1.0),
            Ramp::Out { at, len, hold, .. } => {
                (at.saturating_sub(hold) as f32 / (len.saturating_sub(hold)).max(1) as f32).clamp(0.0, 1.0)
            }
        }
    }

    fn is_automix(self) -> bool {
        match self {
            Ramp::In { automix, .. } | Ramp::Out { automix, .. } => automix,
        }
    }

    fn gain(self) -> f32 {
        let p = self.progress();
        let automix = self.is_automix();
        match self {
            Ramp::In { .. } => {
                if automix {
                    (p * std::f32::consts::FRAC_PI_2).sin()
                } else {
                    p
                }
            }
            Ramp::Out { from, .. } => {
                let curve = if automix {
                    ((1.0 - p) * std::f32::consts::FRAC_PI_2).sin()
                } else {
                    1.0 - p
                };
                from * curve
            }
        }
    }

    /// Dual-band DJ bass-swap gain: outgoing low end ducks smoothly first, incoming low end enters past 35%.
    fn bass_gain(self) -> f32 {
        if !self.is_automix() {
            return self.gain();
        }
        let p = self.progress();
        match self {
            Ramp::In { .. } => {
                let q = ((p - 0.35) / 0.65).clamp(0.0, 1.0);
                (q * std::f32::consts::FRAC_PI_2).sin()
            }
            Ramp::Out { from, .. } => {
                let q = (p * 1.45).clamp(0.0, 1.0);
                from * ((1.0 - q) * std::f32::consts::FRAC_PI_2).sin()
            }
        }
    }
}


#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Normalize {
    Off,
    /// YouTube's (and Spotify's) -14 LUFS.
    #[default]
    Normal,
    /// -19 LUFS, like Spotify's Quiet: more songs line up without being turned up.
    Quiet,
}

impl Normalize {
    pub const ALL: [Self; 3] = [Self::Off, Self::Normal, Self::Quiet];

    pub fn label(self) -> &'static str {
        match self {
            Self::Off => crate::tr!("ui-off"),
            Self::Normal => crate::tr!("ui-normal"),
            Self::Quiet => crate::tr!("ui-quiet"),
        }
    }

    /// As saved: "1" and "0" are what the on/off switch saved before.
    pub fn key(self) -> &'static str {
        match self {
            Self::Off => "0",
            Self::Normal => "1",
            Self::Quiet => "quiet",
        }
    }

    pub fn from_key(key: &str) -> Self {
        Self::ALL.into_iter().find(|l| l.key() == key).unwrap_or_default()
    }

    fn from_u8(v: u8) -> Self {
        Self::ALL.get(v as usize).copied().unwrap_or(Self::Off)
    }

    /// The level, in dB from YouTube's -14 LUFS target.
    fn offset_db(self) -> f32 {
        if self == Self::Quiet { -5.0 } else { 0.0 }
    }
}

/// The most normalization turns a quiet song up. Past this the limiter would be holding
/// it down all the time, which flattens it.
const MAX_BOOST_DB: f32 = 6.0;


const HOLD:u32=1<<31;
const AUTOMIX_FLAG:u32=1<<30;
const FADE_MS_MASK:u32=!(HOLD|AUTOMIX_FLAG);
const QUICK_FADE_MS:u32=40;
/// How long a seek crossfades from where it was to where it's going. Cutting from one
/// spot straight to another clicks; this is too short to hear as a fade, and nothing waits for it.
const SEEK_FADE_MS: u32 = 10;

/// What a seek in place read from the old spot before it went (`at` of them played): the
/// first `from` as they are (the rest of a stereo frame, so the new spot starts on its left
/// channel), the rest crossfaded into the new spot. All as they are if the seek failed.
struct SeekTail {
    old: Vec<f32>,
    at: usize,
    from: usize,
}


const NORM_GLIDE_TAU_MS:u32=5;
const PAUSE_FADE_MS:u32=200;
const INSTANT_FADE_MS:u32=5;

/// Same desktop normalization policy, with source metadata passed explicitly.
/// Loudness is the provider's dB offset from -14 LUFS, not raw integrated LUFS.
pub fn normalization_db(level:Normalize,loudness_db:Option<f32>,bit_perfect:bool)->Option<f32>{
    if bit_perfect||level==Normalize::Off{return None;}
    Some((level.offset_db()-loudness_db.filter(|v|v.is_finite())?).min(MAX_BOOST_DB))
}
pub fn normalization_gain(level:Normalize,loudness_db:Option<f32>,bit_perfect:bool)->f32{
    normalization_db(level,loudness_db,bit_perfect).map_or(1.0,|db|10f32.powf(db/20.0))
}
#[derive(Default)]
pub struct MeterControl{
    fade_out:AtomicU32,
    norm:AtomicU32,
    hush:AtomicBool,
    instant_pause:AtomicBool,
    stopped:AtomicBool,
}
impl MeterControl{
    fn new(gain:f32)->Self{
        Self{norm:AtomicU32::new(gain.to_bits()),..Default::default()}
    }
    pub fn set_normalization(&self,level:Normalize,loudness_db:Option<f32>){
        self.norm.store(normalization_gain(level,loudness_db,false).to_bits(),Ordering::Relaxed);
    }
    pub fn fade_out(&self,ms:u32,automix:bool,hold:bool){
        let duration=ms.clamp(SEEK_FADE_MS,12000);
        self.fade_out.store(duration | (if automix{AUTOMIX_FLAG}else{0}) | (if hold{HOLD}else{0}),Ordering::Relaxed);
    }
    pub fn hush(&self,on:bool,instant:bool){
        self.instant_pause.store(instant,Ordering::Relaxed);
        self.hush.store(on,Ordering::Relaxed);
    }
    pub fn stop(&self){self.stopped.store(true,Ordering::Release);}
}

/// Per-song PCM processing taken from PC Meter::next (normalization, ramp,
/// 140 Hz split, pause glide and original SeekTail). Gapless gating is handled
/// at the session layer. The format is fixed per source.
struct Meter<S>{
    inner:S,
    control:Arc<MeterControl>,
    cur_norm:f32,
    norm_alpha:f32,
    ramp:Option<Ramp>,
    seen_out:u32,
    pause:f32,
    pause_step:f32,
    instant_step:f32,
    phase:usize,
    lp:[f32;8],
    lp_alpha:f32,
    tail:Option<SeekTail>,
}
impl<S:Source> Meter<S>{
    fn samples(&self,ms:u32)->u32{
        let per_sec=self.inner.sample_rate().get() as u64*self.inner.channels().get() as u64;
        (per_sec*ms as u64/1000).max(1) as u32
    }
    fn new(inner:S,control:Arc<MeterControl>,fade_in_ms:u32,automix:bool)->Self{
        let rate=inner.sample_rate().get().max(1) as f32;
        let lp_alpha=1.0-(-2.0*std::f32::consts::PI*140.0/rate).exp();
        let cur_norm=f32::from_bits(control.norm.load(Ordering::Relaxed));
        let mut m=Self{inner,control,cur_norm,norm_alpha:1.0,ramp:None,seen_out:0,pause:1.0,
            pause_step:0.0,instant_step:0.0,phase:0,lp:[0.0;8],lp_alpha,tail:None};
        m.pause_step=1.0/m.samples(PAUSE_FADE_MS) as f32;
        m.instant_step=1.0/m.samples(INSTANT_FADE_MS) as f32;
        m.norm_alpha=1.0-(-1.0/m.samples(NORM_GLIDE_TAU_MS) as f32).exp();
        if fade_in_ms>0{m.ramp=Some(Ramp::In{at:0,len:m.samples(fade_in_ms.min(12000)),automix});}
        m
    }
    /// The next sample from `inner`, or from a seek's `SeekTail`.
    fn raw(&mut self) -> Option<f32> {
        let Some(t) = &mut self.tail else { return self.inner.next() };
        let old = t.old[t.at];
        t.at += 1;
        let s = if t.at > t.from {
            let g = (t.at - t.from) as f32 / (t.old.len() - t.from + 1) as f32;
            // The new spot may be the song's last few ms: the old one still fades out.
            self.inner.next().unwrap_or(0.0) * g + old * (1.0 - g)
        } else {
            old
        };
        if t.at == t.old.len() {
            self.tail = None;
        }
        Some(s)
    }
}
impl<S:Source> Iterator for Meter<S>{
    type Item=f32;
    fn next(&mut self)->Option<f32>{
        if self.control.stopped.load(Ordering::Acquire){return None;}
        let out=self.control.fade_out.load(Ordering::Relaxed);
        if out!=self.seen_out{
            self.seen_out=out;
            let from=self.ramp.map_or(1.0,Ramp::gain);
            let len=self.samples(out&FADE_MS_MASK);
            let automix=(out&AUTOMIX_FLAG)!=0;
            let hold=if out&HOLD!=0{len.saturating_sub(self.samples(QUICK_FADE_MS))}else{0};
            self.ramp=Some(Ramp::Out{from,at:0,len,hold,automix});
        }
        if let Some(Ramp::Out{at,len,..})=self.ramp && at>=len{return None;}
        let target_norm=f32::from_bits(self.control.norm.load(Ordering::Relaxed));
        if self.cur_norm!=target_norm{
            let diff=target_norm-self.cur_norm;
            self.cur_norm=if diff.abs()<1e-5{target_norm}else{self.cur_norm+diff*self.norm_alpha};
        }
        let raw_sample=self.raw()?;
        let mut s=raw_sample*self.cur_norm;
        if let Some(ramp)=&mut self.ramp{
            if ramp.is_automix(){
                let ch=self.phase.min(self.lp.len()-1);
                let lp=self.lp[ch]+self.lp_alpha*(s-self.lp[ch]);
                self.lp[ch]=lp;
                let hp=s-lp;
                s=lp*ramp.bass_gain()+hp*ramp.gain();
            }else{s*=ramp.gain();}
            match ramp{
                Ramp::In{at,len,..}=>{*at+=1;if *at>=*len{self.ramp=None;}},
                Ramp::Out{at,..}=>*at+=1,
            }
        }
        let target=if self.control.hush.load(Ordering::Relaxed){0.0}else{1.0};
        if self.pause!=target{
            let step=if self.control.instant_pause.load(Ordering::Relaxed){self.instant_step}else{self.pause_step};
            self.pause=if target>self.pause{(self.pause+step).min(1.0)}else{(self.pause-step).max(0.0)};
        }
        s*=self.pause;
        self.phase=(self.phase+1)%self.inner.channels().get() as usize;
        Some(s)
    }
}
impl<S:Source> Source for Meter<S>{
    fn current_span_len(&self)->Option<usize>{self.inner.current_span_len()}
    fn channels(&self)->rodio::ChannelCount{self.inner.channels()}
    fn sample_rate(&self)->rodio::SampleRate{self.inner.sample_rate()}
    fn total_duration(&self)->Option<Duration>{self.inner.total_duration()}
    /// It reads on to the end of the stereo frame it's in first: rodio can seek between left
    /// and right, and the new spot starts on the left. Heard, a few ms more, to crossfade into it.
    fn try_seek(&mut self, pos: Duration) -> Result<(), rodio::source::SeekError> {
        let ch = self.inner.channels().get() as usize;
        let pad = (ch - self.phase) % ch;
        let n = pad + if self.pause > 0.0 { self.samples(SEEK_FADE_MS) as usize / ch * ch } else { 0 };
        let old: Vec<f32> = std::iter::from_fn(|| self.raw()).take(n).collect();
        let done = self.inner.try_seek(pos);
        let from = if done.is_ok() { pad.min(old.len()) } else { old.len() };
        self.tail = (!old.is_empty()).then_some(SeekTail { old, at: 0, from });
        done
    }
}

/// Actual Rodio single PCM mixer with original Tempo per source and post-mix
/// desktop DSP. The Android audio output adapter must own/pull this on one
/// worker. It is not connected to MediaSession or AudioTrack yet.
pub struct DesktopMixer{
    mixer:Mixer,
    output:MixerSource,
    dsp:DesktopDsp,
    // Keep at most an outgoing and incoming source in this migration stage.
    current:Option<Arc<MeterControl>>,
    outgoing:Option<Arc<MeterControl>>,
    pub speed:Arc<Speed>,
}
impl DesktopMixer{
    pub fn new(rate:u32)->Option<Self>{
        let dsp=DesktopDsp::new(rate)?;
        let (mixer,output)=rodio::mixer::mixer(NonZero::new(2).unwrap(),NonZero::new(rate)?);
        Some(Self{mixer,output,dsp,current:None,outgoing:None,speed:Arc::new(Speed::default())})
    }
    pub fn dsp(&self)->&DesktopDsp{&self.dsp}
    pub(crate) fn dsp_mut(&mut self)->&mut DesktopDsp{&mut self.dsp}
    /// Install a source already positioned at its start cue. Its song clock
    /// is the desktop Tempo clock. Control and pull are serialized by &mut self.
    pub fn start<S:Source+Send+'static>(&mut self,source:S,at:Duration,
        fade_ms:u32,automix:bool,hold:bool,level:Normalize,loudness_db:Option<f32>)->Option<Arc<AtomicU64>>{
        self.install(source,at,fade_ms,automix,hold,level,loudness_db,QUICK_FADE_MS,true)
    }
    /// PC put_in: a replacement decoder crossfades for 10 ms while playing;
    /// a paused replacement does not overlap. No platform sink reset here.
    pub(crate) fn replace_for_seek<S:Source+Send+'static>(&mut self,source:S,at:Duration,
        playing:bool,level:Normalize,loudness_db:Option<f32>)->Option<Arc<AtomicU64>>{
        self.install(source,at,if playing{SEEK_FADE_MS}else{0},false,false,level,loudness_db,SEEK_FADE_MS,true)
    }
    /// PC skip during an overlap: short outgoing fade, incoming at full gain.
    pub(crate) fn manual_start<S:Source+Send+'static>(&mut self,source:S,at:Duration,
        fade_ms:u32,automix:bool,hold:bool,quick:bool)->Option<Arc<AtomicU64>>{
        self.install(source,at,fade_ms,automix,hold,Normalize::Off,None,QUICK_FADE_MS,!quick)
    }
    fn install<S:Source+Send+'static>(&mut self,source:S,at:Duration,
        fade_ms:u32,automix:bool,hold:bool,level:Normalize,loudness_db:Option<f32>,minimum:u32,fade_in:bool)->Option<Arc<AtomicU64>>{
        if !(1..=8).contains(&source.channels().get())||!(8000..=192000).contains(&source.sample_rate().get()){return None;}
        if let Some(old)=self.outgoing.take(){old.stop();}
        let mut fade=0;
        if let Some(old)=self.current.take(){
            if fade_ms==0{old.stop();}
            else{fade=fade_ms.clamp(minimum,12000);old.fade_out(fade,automix,hold);self.outgoing=Some(old);}
        }
        self.dsp.set_normalization_limiter(level!=Normalize::Off);
        let clock=Arc::new(AtomicU64::new(0));
        let tempo=Tempo::new(source,self.speed.clone(),at,clock.clone());
        let control=Arc::new(MeterControl::new(normalization_gain(level,loudness_db,false)));
        self.mixer.add(Meter::new(tempo,control.clone(),if fade_in{fade}else{0},automix));
        self.current=Some(control);
        Some(clock)
    }
    pub fn set_normalization(&self,level:Normalize,loudness_db:Option<f32>){
        self.dsp.set_normalization_limiter(level!=Normalize::Off);
        if let Some(c)=&self.current{c.set_normalization(level,loudness_db);}
    }
    pub fn hush(&self,on:bool,instant:bool){
        for c in [&self.current,&self.outgoing].into_iter().flatten(){c.hush(on,instant);}
    }
    pub fn stop(&mut self){
        if let Some(c)=self.current.take(){c.stop();}
        if let Some(c)=self.outgoing.take(){c.stop();}
    }
    /// Pull full stereo frames. One output stream, with EQ/reverb/stereo/limiter
    /// after summation. No synthetic PCM on underrun; caller owns output timing.
    /// Limiter tail drain and gapless handoff are not yet wired.
    pub(crate) fn drain_limiter(&mut self,out:&mut [f32]){
        for pair in out.chunks_exact_mut(2){pair.copy_from_slice(&self.dsp.drain_frame());}
    }
    pub fn render(&mut self,out:&mut [f32])->usize{
        let mut n=0;
        for pair in out.chunks_exact_mut(2){
            // Rodio advances sample_count even when next() returns None.
            // Always pull both channels before deciding whether to stop.
            // Otherwise an empty pull leaves the mixer on the right-channel
            // phase, and a subsequently queued source cannot start there.
            // No source can be added concurrently: start/render require &mut self.
            let left=self.output.next();
            let right=self.output.next();
            let (Some(l),Some(r))=(left,right) else {break;};
            let mut frame=[l,r];
            self.dsp.frame(&mut frame);
            pair.copy_from_slice(&frame);n+=2;
        }
        out[n..].fill(0.0);
        n
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use rodio::buffer::SamplesBuffer;
    fn stereo(l:f32,r:f32)->SamplesBuffer{
        SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),
            (0..96000).flat_map(|_|[l,r]).collect::<Vec<_>>())
    }
    #[test]fn seek_tail_preserves_stereo_and_crossfades(){
        let samples=(0..48000).flat_map(|i|if i<24000{[0.25,-0.25]}else{[-0.25,0.25]}).collect::<Vec<_>>();
        let buf=SamplesBuffer::new(NonZero::new(2).unwrap(),NonZero::new(48000).unwrap(),samples);
        let t=Tempo::new(buf,Arc::new(Speed::default()),Duration::ZERO,Arc::new(AtomicU64::new(0)));
        let mut meter=Meter::new(t,Arc::new(MeterControl::new(1.0)),0,false);
        let old:Vec<_>=meter.by_ref().take(441).collect();
        assert_eq!(old[440],0.25);
        meter.try_seek(Duration::from_millis(600)).unwrap();
        let v:Vec<_>=meter.by_ref().take(1201).collect();
        assert_eq!(v[0],-0.25);
        assert!(v[1]>0.24&&v[2]< -0.24);
        assert!(v[959]< -0.24&&v[960]>0.24);
        assert_eq!(v[1200],0.25);
        assert_eq!(v.len(),1201);
    }
    #[test]fn replacement_seek_has_ten_ms_overlap(){
        let mut m=DesktopMixer::new(48000).unwrap();
        m.start(stereo(0.2,-0.2),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
        let mut out=vec![0.0;4096];assert_eq!(m.render(&mut out),4096);
        m.replace_for_seek(stereo(0.6,-0.6),Duration::from_millis(100),true,Normalize::Off,None).unwrap();
        assert_eq!(m.render(&mut out),4096);
        assert!((out[192]-0.2).abs()<0.002);
        assert!((out[672]-0.4).abs()<0.003);
        assert!((out[1152]-0.6).abs()<0.002);
        assert!((out[4095]+0.6).abs()<0.002);
    }
    #[test]fn desktop_ramp_shapes(){
        let i=Ramp::In{at:50,len:100,automix:false};
        let o=Ramp::Out{from:1.0,at:50,len:100,hold:0,automix:false};
        assert_eq!(i.gain(),0.5);assert_eq!(o.gain(),0.5);
        let a=Ramp::In{at:50,len:100,automix:true};
        let b=Ramp::Out{from:1.0,at:50,len:100,hold:0,automix:true};
        assert!((a.gain()*a.gain()+b.gain()*b.gain()-1.0).abs()<1e-6);
        assert_eq!(Ramp::In{at:20,len:100,automix:true}.bass_gain(),0.0);
        assert_eq!(Ramp::Out{from:1.0,at:80,len:100,hold:0,automix:true}.bass_gain(),0.0);
        assert_eq!(Ramp::Out{from:1.0,at:50,len:100,hold:60,automix:false}.gain(),1.0);
    }
    #[test]fn desktop_norm_policy(){
        assert_eq!(normalization_db(Normalize::Normal,Some(3.0),false),Some(-3.0));
        assert_eq!(normalization_db(Normalize::Quiet,Some(3.0),false),Some(-8.0));
        assert_eq!(normalization_db(Normalize::Normal,Some(-20.0),false),Some(6.0));
        assert_eq!(normalization_gain(Normalize::Off,Some(10.0),false),1.0);
        assert_eq!(normalization_gain(Normalize::Normal,Some(10.0),true),1.0);
        assert_eq!(normalization_gain(Normalize::Normal,None,false),1.0);
    }
    #[test]fn one_mixer_linear_overlap_and_stereo(){
        let mut m=DesktopMixer::new(48000).unwrap();
        let clock=m.start(stereo(0.2,-0.2),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
        let mut warm=vec![0.0;9600];assert_eq!(m.render(&mut warm),warm.len());
        assert!((warm[9598]-0.2).abs()<1e-5);
        assert!((warm[9599]+0.2).abs()<1e-5);
        assert!(clock.load(Ordering::Relaxed)>0);
        m.start(stereo(0.6,-0.6),Duration::ZERO,1000,false,false,Normalize::Off,None).unwrap();
        let mut mixed=vec![0.0;120000];assert_eq!(m.render(&mut mixed),mixed.len());
        // Account for 2 ms downstream lookahead and the per-sample ramps.
        assert!((mixed[48192]-0.4).abs()<0.003);
        assert!((mixed[48193]+0.4).abs()<0.003);
        assert!((mixed[119998]-0.6).abs()<1e-5);
        assert!((mixed[119999]+0.6).abs()<1e-5);
    }
    #[test]fn auto_bass_crossover_matches_original_ramp(){
        let ramp=Ramp::In{at:20,len:100,automix:true};
        let control=Arc::new(MeterControl::new(1.0));
        let mut m=Meter::new(stereo(0.25,-0.25),control,1000,true);
        m.ramp=Some(Ramp::In{at:19200,len:96000,automix:true});
        // First PCM sample after entering the ramp: original one-pole formula.
        let lp=m.lp_alpha*0.25;
        assert!((m.next().unwrap()-((0.25-lp)*ramp.gain()+lp*ramp.bass_gain())).abs()<1e-6);
    }
    #[test]fn empty_and_stop(){
        let mut m=DesktopMixer::new(48000).unwrap();
        let mut out=[1.0;32];assert_eq!(m.render(&mut out),0);assert_eq!(out,[0.0;32]);
        m.start(stereo(0.1,0.1),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
        assert_eq!(m.render(&mut out),32);m.stop();
        assert_eq!(m.render(&mut out),0);assert_eq!(out,[0.0;32]);
    }
    #[test]fn restart_after_repeated_empty_pulls_and_stop(){
        let mut m=DesktopMixer::new(48000).unwrap();
        let mut out=vec![1.0;4097];
        for _ in 0..3{
            for _ in 0..3{
                assert_eq!(m.render(&mut out),0);
                assert!(out.iter().all(|&v|v==0.0));
            }
            m.start(stereo(0.25,-0.5),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
            assert_eq!(m.render(&mut out),4096);
            // Check beyond the downstream limiter lookahead.
            assert!((out[4094]-0.25).abs()<1e-5);
            assert!((out[4095]+0.5).abs()<1e-5);
            assert_eq!(out[4096],0.0);
            m.stop();
        }
    }
    #[test]fn restart_after_natural_eof(){
        let mut m=DesktopMixer::new(48000).unwrap();
        m.start(stereo(0.1,-0.1),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
        let mut all=vec![1.0;200000];
        let n=m.render(&mut all);
        assert!(n>0 && n<all.len() && n%2==0);
        assert!(all[n..].iter().all(|&v|v==0.0));
        // The preceding oversized render already encountered EOF.
        // No additional empty render is needed to start the next source.
        m.start(stereo(-0.2,0.3),Duration::ZERO,0,false,false,Normalize::Off,None).unwrap();
        let mut out=vec![0.0;4096];
        assert_eq!(m.render(&mut out),4096);
        assert!((out[4094]+0.2).abs()<1e-5);
        assert!((out[4095]-0.3).abs()<1e-5);
    }
}

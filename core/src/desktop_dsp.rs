//! Android platform adapter for the desktop Bridge processing order.
//! The DSP implementations in desktop/ are upstream bytes, not reimplementations.
use crate::desktop::{eq, limiter, reverb, stereo, spectrum};
use std::sync::{Arc, atomic::{AtomicBool, AtomicU32, Ordering}};

pub struct DesktopDsp {
    eq_params: Arc<eq::EqParams>,
    stereo_params: Arc<stereo::StereoParams>,
    reverb_params: Arc<reverb::ReverbParams>,
    limit: Arc<AtomicBool>,
    eq: eq::Eq,
    stereo: stereo::Stereo,
    reverb: reverb::Reverb,
    limiter: limiter::Limiter,
    rate:u32,
    spectrum:Option<spectrum::Spectrum>,
    bars:spectrum::Bars,
}
impl DesktopDsp {
    pub fn new(rate: u32) -> Option<Self> {
        if !(8000..=192000).contains(&rate) { return None; }
        let eq_params=Arc::new(eq::EqParams::default());
        let stereo_params=Arc::new(stereo::StereoParams::default());
        let reverb_params=Arc::new(reverb::ReverbParams::default());
        let limit=Arc::new(AtomicBool::new(false));
        Some(Self {
            eq: eq::Eq::new(eq_params.clone(), rate, 2),
            stereo: stereo::Stereo::new(stereo_params.clone(), rate),
            reverb: reverb::Reverb::new(reverb_params.clone(), rate),
            limiter: limiter::Limiter::new(limit.clone(), rate, 2),
            eq_params, stereo_params, reverb_params, limit,
            rate,spectrum:None,bars:std::array::from_fn(|_|AtomicU32::new(0)),
        })
    }
    pub fn configure(&self, eq_on:bool, gains:&eq::Gains, no_clip:bool, limit:bool,
        crossfeed:i32, mono:bool, balance:i32, amount:i32, room:i32) {
        let gains=gains.map(|g|if g.is_finite(){g.clamp(-eq::MAX_DB,eq::MAX_DB)}else{0.0});
        self.eq_params.set(eq_on,&gains,no_clip);
        self.limit.store(limit,Ordering::Relaxed);
        self.stereo_params.set(stereo::Settings {
            crossfeed:stereo::Crossfeed::ALL[crossfeed.clamp(0,3) as usize],
            mono,balance:balance.clamp(-100,100) as i8,
        });
        self.reverb_params.set(amount.clamp(0,100) as u8,reverb::RoomSize::ALL[room.clamp(0,2) as usize]);
    }
    pub(crate) fn set_normalization_limiter(&self,on:bool){self.limit.store(on,Ordering::Relaxed);}
    pub fn set_spectrum(&mut self,on:bool){
        if on{
            if self.spectrum.is_none(){self.spectrum=Some(spectrum::Spectrum::new(self.rate,2));}
        }else{
            self.spectrum=None;
            for b in &self.bars{b.store(0,Ordering::Relaxed);}
        }
    }
    pub fn spectrum_values(&self)->[f32;spectrum::BARS]{
        std::array::from_fn(|i|f32::from_bits(self.bars[i].load(Ordering::Relaxed)))
    }
    pub fn frame(&mut self, frame:&mut [f32;2]) {
        if let Some(s)=&mut self.spectrum{for &v in frame.iter(){s.push(v,&self.bars);}}
        for (c,s) in frame.iter_mut().enumerate(){*s=self.eq.process(*s,c);}
        if self.reverb.process(frame){self.limiter.boost();}
        self.stereo.process(frame);
        if self.stereo.boosts(){self.limiter.boost();}
        for (c,s) in frame.iter_mut().enumerate(){*s=self.limiter.process(*s,c);}
    }
    // Drain the fixed lookahead only. Reverb tail continuity across stream
    // changes requires the future common mixer.
    pub fn drain_frame(&mut self)->[f32;2]{
        [self.limiter.process(0.0,0),self.limiter.process(0.0,1)]
    }
    pub fn pcm16(&mut self, samples:&mut [i16], drain:bool) -> bool {
        if samples.len()%2!=0{return false;}
        for pair in samples.chunks_exact_mut(2){
            let mut f=[pair[0] as f32/32768.0,pair[1] as f32/32768.0];
            if drain{f=self.drain_frame();}else{self.frame(&mut f);}
            for (s,v) in pair.iter_mut().zip(f){
                *s=(v*32768.0).round().clamp(-32768.0,32767.0) as i16;
            }
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn neutral_matches_desktop_limiter() {
        let mut dsp=DesktopDsp::new(48000).unwrap();
        let mut expected=limiter::Limiter::new(Arc::new(AtomicBool::new(false)),48000,2);
        for i in 0..4000 {
            let s=(i as f32*0.013).sin()*0.5;
            let mut frame=[s,-s];
            dsp.frame(&mut frame);
            assert_eq!(frame,[expected.process(s,0),expected.process(-s,1)]);
        }
    }
    #[test] fn pcm16_delay_and_drain(){
        let mut dsp=DesktopDsp::new(48000).unwrap();
        let mut data=vec![0i16;400];
        data[0]=1234;data[1]=-5678;
        assert!(dsp.pcm16(&mut data,false));
        assert!(data[..192].iter().all(|x|*x==0));
        assert_eq!(&data[192..194],&[1234,-5678]);
        assert!(dsp.pcm16(&mut [0;192],true));
        assert!(!dsp.pcm16(&mut [0;3],false));
    }
    #[test] fn spectrum_only_when_enabled(){
        let mut dsp=DesktopDsp::new(48000).unwrap();
        for i in 0..2048{let v=(i as f32*0.13).sin()*0.5;dsp.frame(&mut [v,v]);}
        assert!(dsp.spectrum_values().iter().all(|&v|v==0.0));
        dsp.set_spectrum(true);
        for i in 0..4096{let v=(i as f32*0.13).sin()*0.5;dsp.frame(&mut [v,v]);}
        assert!(dsp.spectrum_values().iter().any(|&v|v>0.1));
        dsp.set_spectrum(false);
        assert!(dsp.spectrum_values().iter().all(|&v|v==0.0));
    }
    #[test] fn validates_rate(){assert!(DesktopDsp::new(0).is_none());assert!(DesktopDsp::new(192001).is_none());}
}

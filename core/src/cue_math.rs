//! Cue algorithms extracted from PC src/audio.rs at b5ed57c3ec39a1772886c4705c46daccf5cfff2d.
use std::time::Duration;
pub const TAIL:Duration=Duration::from_secs(30);
pub const TAIL_WINDOW:Duration=Duration::from_millis(50);
const SILENT_DB:f32=-60.0;
pub const MAX_LEAD:Duration=Duration::from_secs(8);
pub const LEAD_MARGIN:Duration=Duration::from_secs(2);
#[derive(Clone,Copy,Debug,Default,PartialEq)]
pub struct Tail {pub silence:Duration,pub fade:Duration}
impl Tail {
    pub fn measure(levels: &[f32], window: Duration) -> Self {
        let mut sorted = levels.to_vec();
        sorted.sort_by(f32::total_cmp);
        let Some(&loud) = sorted.get(sorted.len() * 95 / 100) else { return Self::default() };
        let quiet = (loud - 50.0).min(SILENT_DB);
        let end = levels.iter().rposition(|&l| l > quiet).map_or(0, |i| i + 1);
        let fade_from = levels[..end].iter().rposition(|&l| l >= loud - 6.0).map_or(0, |i| i + 1);
        Self { silence: window * (levels.len() - end) as u32, fade: window * (end - fade_from) as u32 }
    }
}
pub fn levels(src: &mut impl Iterator<Item = f32>, channels: usize, rate: u32) -> Vec<f32> {
    let n = ((TAIL_WINDOW.as_secs_f64() * rate as f64) as usize).max(1) * channels;
    std::iter::from_fn(|| window_db(src, n)).collect()
}
fn window_db(src: &mut impl Iterator<Item = f32>, n: usize) -> Option<f32> {
    let (sum, count) = src.take(n).fold((0.0, 0), |(sum, count), s| (sum + s * s, count + 1));
    (count > 0).then(|| 10.0 * (sum / count as f32).log10())
}
pub fn skip_lead_at(src: &mut impl Iterator<Item = f32>, channels: usize, rate: u32, max: Duration, threshold_db: f32) -> Duration {
    let frames = (rate as usize / 100).max(1);
    let most = (max.as_secs_f64() * rate as f64) as usize;
    let mut skipped = 0;
    while skipped < most
        && let Some(db) = window_db(src, frames * channels)
    {
        skipped += frames;
        if db > threshold_db {
            break;
        }
    }
    Duration::from_secs(1) * skipped as u32 / rate
}
pub fn bpm(levels:&[f32])->Option<f32>{
    let mut flux = Vec::with_capacity(levels.len());
    let mut prev = f32::NEG_INFINITY;
    for &l in levels {
        let amp = if l.is_finite() { 10f32.powf(l / 20.0) } else { 0.0 };
        let p_amp = if prev.is_finite() { 10f32.powf(prev / 20.0) } else { 0.0 };
        flux.push((amp - p_amp).max(0.0));
        prev = l;
    }
    crate::mix::estimate_bpm_from_flux(&flux, TAIL_WINDOW.as_millis() as u32)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn intro_first_audible_window(){
        let samples=std::iter::repeat_n(0.0,96000).chain(std::iter::repeat_n(0.1,96000));
        assert_eq!(skip_lead_at(&mut samples.clone(),2,48000,MAX_LEAD,-46.0),Duration::from_millis(1010));
        assert_eq!(skip_lead_at(&mut samples.clone(),2,48000,Duration::from_millis(500),-46.0),Duration::from_millis(500));
        let mut quiet=std::iter::repeat_n(0.002,96000);
        assert_eq!(skip_lead_at(&mut quiet,2,48000,MAX_LEAD,-60.0),Duration::from_millis(10));
    }
    #[test]fn tail_pc_percentile(){
        let mut v=vec![-10.0;500];v.extend(vec![-30.0;80]);v.extend(vec![-90.0;20]);
        let t=Tail::measure(&v,TAIL_WINDOW);
        assert_eq!(t.silence,Duration::from_secs(1));assert_eq!(t.fade,Duration::from_secs(4));
    }
    #[test]fn rms_windows_match(){
        let v=levels(&mut std::iter::repeat_n(0.5,4800),2,48000);
        assert_eq!(v.len(),1);assert!((v[0]+6.0206).abs()<0.0001);
    }
}

//! Portable AutoMix analysis from desktop mix.rs (GPL-3.0-only).
//! JNI pitch ratio and AutoMix duration policy are wired into Android; BPM uses Kotlin PCM analysis.

pub mod limiter;

/// Equal-power fade envelope, for future dual-stream mixer integration.
pub fn equal_power_gains(progress: f32) -> (f32, f32) {
    let t = if progress.is_finite() { progress.clamp(0.0, 1.0) } else { 0.0 };
    let angle = t * std::f32::consts::FRAC_PI_2;
    (angle.cos().max(0.0), angle.sin())
}


/// Estimates tempo in `[65.0..=180.0]` BPM from per-window energy onset flux values
/// (e.g. `window_ms = 50` ms = 20 Hz frame rate) via normalized autocorrelation.
pub fn estimate_bpm_from_flux(flux: &[f32], window_ms: u32) -> Option<f32> {
    if flux.len() < 32 || window_ms == 0 {
        return None;
    }
    let min_lag = (60_000.0 / (180.0 * window_ms as f32)).round() as usize;
    let max_lag = (60_000.0 / (65.0 * window_ms as f32)).round() as usize;
    let min_lag = min_lag.max(2);
    let max_lag = max_lag.min(flux.len() / 2);
    if max_lag <= min_lag {
        return None;
    }

    let mean = flux.iter().copied().sum::<f32>() / flux.len() as f32;
    let centered: Vec<f32> = flux.iter().map(|v| (*v - mean).max(0.0)).collect();
    let total_energy: f32 = centered.iter().map(|v| v * v).sum();
    if total_energy <= 1e-9 {
        return None;
    }

    let mut best_lag = 0usize;
    let mut best_score = 0.0f32;
    for lag in min_lag..=max_lag {
        let mut dot = 0.0f32;
        let count = centered.len() - lag;
        for i in 0..count {
            dot += centered[i] * centered[i + lag];
        }
        let norm = dot / total_energy;
        if norm > best_score {
            best_score = norm;
            best_lag = lag;
        }
    }

    if best_lag == 0 || best_score < 0.14 {
        return None;
    }
    let mut bpm = 60_000.0 / (best_lag as f32 * window_ms as f32);
    while bpm < 75.0 {
        bpm *= 2.0;
    }
    while bpm > 175.0 {
        bpm *= 0.5;
    }
    Some(bpm)
}

/// Chooses an intelligent AutoMix blend length in milliseconds `[3500..=9000]`
/// considering user base fade setting, detected natural outro decay, and track tempo.
pub fn automix_transition_ms(base_ms: u32, natural_fade_ms: u32, bpm: Option<f32>) -> u32 {
    let target = base_ms.clamp(3500, 9500) as f32;
    if natural_fade_ms >= 4200 {
        // Track already fades smoothly: blend quicker so energy stays buoyant.
        return natural_fade_ms.clamp(3500, 4800);
    }
    if let Some(bpm) = bpm.filter(|&b| (65.0..=180.0).contains(&b)) {
        let beat_ms = 60_000.0 / bpm;
        let mut best_ms = target;
        let mut best_dist = f32::MAX;
        for beats in [4.0f32, 8.0, 12.0, 16.0] {
            let cand = beats * beat_ms;
            if (3800.0..=9500.0).contains(&cand) {
                let d = (cand - target).abs();
                if d < best_dist {
                    best_dist = d;
                    best_ms = cand;
                }
            }
        }
        return best_ms.round().clamp(3500.0, 9500.0) as u32;
    }
    target.round().clamp(4000.0, 8000.0) as u32
}

/// Ported from desktop audio/tempo.rs.
pub fn pitch_ratio(semitones: i32) -> f32 { 2f64.powf(semitones.clamp(-12, 12) as f64 / 12.0) as f32 }

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeCore_nativePitchRatio(
    _env: *mut core::ffi::c_void, _this: *mut core::ffi::c_void, semitones: i32,
) -> f32 { pitch_ratio(semitones) }

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeCore_nativeTransitionMs(
    _env: *mut core::ffi::c_void, _this: *mut core::ffi::c_void,
    base_ms:i32, fade_ms:i32, bpm:f32,
) -> i32 {
    automix_transition_ms(base_ms.clamp(1000,12000) as u32,fade_ms.max(0) as u32,
        if bpm.is_finite() && (65.0..=180.0).contains(&bpm) {Some(bpm)} else {None}) as i32
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn equal_power_envelope() {
        assert_eq!(equal_power_gains(0.0), (1.0, 0.0));
        assert_eq!(equal_power_gains(1.0), (0.0, 1.0));
        let (a,b) = equal_power_gains(0.5);
        assert!((a*a+b*b-1.0).abs()<1e-6);
        assert_eq!(equal_power_gains(f32::NAN), (1.0, 0.0));
        assert_eq!(equal_power_gains(-1.0), (1.0, 0.0));
    }
    #[test] fn octave() { assert_eq!(pitch_ratio(12), 2.0); assert_eq!(pitch_ratio(-12), 0.5); }
    #[test] fn bpm_and_transition() {
        let mut flux = vec![0.02; 80];
        for i in (0..80).step_by(10) { flux[i] = 1.0; }
        assert!((estimate_bpm_from_flux(&flux, 50).unwrap()-120.0).abs()<6.0);
        assert_eq!(automix_transition_ms(6000, 1200, Some(120.0)), 6000);
    }
}

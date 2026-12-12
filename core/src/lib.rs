//! Desktop-first MusicKioku Rust core (GPL-3.0-only).
//! Upstream modules are pinned; Android adapters remain separate.

// Translation adapter for upstream label methods; actual Android UI is localized separately.
#[macro_export]
macro_rules! tr { ($key:literal) => { $key }; }
pub mod desktop;
pub use desktop::limiter;
pub mod desktop_dsp;
mod desktop_jni;

/// Equal-power fade envelope, for future dual-stream mixer integration.
pub fn equal_power_gains(progress: f32) -> (f32, f32) {
    let t = if progress.is_finite() { progress.clamp(0.0, 1.0) } else { 0.0 };
    let angle = t * std::f32::consts::FRAC_PI_2;
    (angle.cos().max(0.0), angle.sin())
}


pub mod mix;
mod queue_mix_jni;
pub mod model;
pub mod locale;
pub use mix::{estimate_bpm_from_flux,automix_transition_ms};
pub use desktop::tempo::pitch_ratio;
mod automix_jni;
pub mod cue_math;
#[cfg(unix)]
mod local_cues;

// Label adapter only until the original i18n engine is ported; no domain logic changed.
mod i18n {
    pub fn content_language_name(code:&str)->String {
        crate::locale::language(code).map_or_else(||code.to_owned(),|entry|entry.1.to_owned())
    }
}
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

pub mod desktop_mixer;

#[cfg(unix)]
mod native_output;

pub mod desktop_shuffle;
mod shuffle_jni;

// Phase 3: original range geometry and FLAC metadata, Android bounded transport adapter.
pub mod stream_layout;
pub mod range_buffer;
mod dash_flac;
mod dash_manifest;
mod hls;
mod opus;
mod stream;
mod online_manifest;

mod range_jni;

mod stream_decoder;

// Phase 4: bounded QuickJS engine foundation, not connected to installed extensions.
mod extension_vm;

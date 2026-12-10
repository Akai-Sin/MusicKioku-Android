//! The PCM collection belongs to the Android transport layer. Use the exact
//! desktop scan_analysis positive-amplitude flux and desktop mix estimator.
use jni::{JNIEnv,objects::{JObject,JFloatArray},sys::jfloat};
use std::panic::{catch_unwind,AssertUnwindSafe};

pub fn estimate_from_rms(rms:&[f32])->Option<f32>{
    if !(32..=600).contains(&rms.len()){return None;}
    let mut flux=Vec::with_capacity(rms.len());
    let mut prev=0.0f32;
    for &value in rms {
        let amp=if value.is_finite(){value.clamp(0.0,1.0)}else{0.0};
        flux.push((amp-prev).max(0.0));
        prev=amp;
    }
    crate::mix::estimate_bpm_from_flux(&flux,50)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeCore_nativeEstimateBpm(
    env:JNIEnv,_obj:JObject,rms:JFloatArray)->jfloat{
    catch_unwind(AssertUnwindSafe(||{
        let Ok(n)=env.get_array_length(&rms)else{return 0.0;};
        if !(32..=600).contains(&n){return 0.0;}
        let mut samples=[0.0f32;600];
        if env.get_float_array_region(&rms,0,&mut samples[..n as usize]).is_err(){return 0.0;}
        estimate_from_rms(&samples[..n as usize]).unwrap_or(0.0)
    })).unwrap_or(0.0)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn uses_desktop_estimator(){
        let levels:Vec<f32>=(0..600).map(|i|if i%10==0{0.8}else{0.02}).collect();
        let mut prev=0.0f32;
        let flux:Vec<f32>=levels.iter().map(|&v|{let f=(v-prev).max(0.0);prev=v;f}).collect();
        assert_eq!(estimate_from_rms(&levels),crate::mix::estimate_bpm_from_flux(&flux,50));
        assert!((estimate_from_rms(&levels).unwrap()-120.0).abs()<6.0);
    }
    #[test]fn silence_and_bounds(){
        assert_eq!(estimate_from_rms(&[0.0;600]),None);
        assert_eq!(estimate_from_rms(&[f32::NAN;600]),None);
        assert_eq!(estimate_from_rms(&[1.0;31]),None);
        assert_eq!(estimate_from_rms(&[1.0;601]),None);
    }
}

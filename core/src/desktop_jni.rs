//! JNI boundary: opaque numeric IDs, bounded copies, no raw native handles.
use crate::desktop_dsp::DesktopDsp;
use jni::{JNIEnv,objects::{JObject,JFloatArray,JShortArray},sys::{jboolean,jint,jlong,JNI_TRUE,JNI_FALSE}};
use std::{collections::HashMap,sync::{Mutex,OnceLock,atomic::{AtomicI64,Ordering}},panic::{catch_unwind,AssertUnwindSafe}};
static ENGINES:OnceLock<Mutex<HashMap<i64,DesktopDsp>>>=OnceLock::new();
static NEXT:AtomicI64=AtomicI64::new(1);
fn engines()->&'static Mutex<HashMap<i64,DesktopDsp>>{ENGINES.get_or_init(||Mutex::new(HashMap::new()))}
fn safe_bool(f:impl FnOnce()->bool)->jboolean{
    if catch_unwind(AssertUnwindSafe(f)).unwrap_or(false){JNI_TRUE}else{JNI_FALSE}
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_create(_env:JNIEnv,_obj:JObject,rate:jint)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        let Some(engine)=DesktopDsp::new(rate as u32)else{return 0};
        let Ok(mut all)=engines().lock()else{return 0};
        if all.len()>=8{return 0;}
        let id=NEXT.fetch_add(1,Ordering::Relaxed);
        if id<=0{return 0;}
        all.insert(id,engine);id
    })).unwrap_or(0)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_destroy(_env:JNIEnv,_obj:JObject,id:jlong){
    let _=catch_unwind(AssertUnwindSafe(||{if let Ok(mut all)=engines().lock(){all.remove(&id);}}));
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_configure(env:JNIEnv,_obj:JObject,id:jlong,
    eq_on:jboolean,gains:JFloatArray,no_clip:jboolean,limit:jboolean,crossfeed:jint,mono:jboolean,balance:jint,amount:jint,room:jint)->jboolean{
    safe_bool(||{
        if env.get_array_length(&gains).ok()!=Some(10){return false;}
        let mut g=[0.0f32;10];
        if env.get_float_array_region(&gains,0,&mut g).is_err(){return false;}
        let Ok(all)=engines().lock()else{return false;};
        let Some(e)=all.get(&id)else{return false;};
        e.configure(eq_on!=0,&g,no_clip!=0,limit!=0,crossfeed,mono!=0,balance,amount,room);
        true
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_process(env:JNIEnv,_obj:JObject,id:jlong,
    samples:JShortArray,count:jint,drain:jboolean)->jboolean{
    safe_bool(||{
        if count<=0||count>4096||count%2!=0||env.get_array_length(&samples).map_or(true,|n|count>n){return false;}
        let mut buf=[0i16;4096];
        let slice=&mut buf[..count as usize];
        if drain==0&&env.get_short_array_region(&samples,0,slice).is_err(){return false;}
        {
            let Ok(mut all)=engines().lock()else{return false;};
            let Some(e)=all.get_mut(&id)else{return false;};
            if !e.pcm16(slice,drain!=0){return false;}
        }
        env.set_short_array_region(&samples,0,slice).is_ok()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_setSpectrum(_env:JNIEnv,_obj:JObject,id:jlong,on:jboolean)->jboolean{
    safe_bool(||{
        let Ok(mut all)=engines().lock()else{return false;};
        let Some(e)=all.get_mut(&id)else{return false;};
        e.set_spectrum(on!=0);true
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeDesktopDsp_readSpectrum(env:JNIEnv,_obj:JObject,id:jlong,out:JFloatArray)->jboolean{
    safe_bool(||{
        if env.get_array_length(&out).ok()!=Some(crate::desktop::spectrum::BARS as i32){return false;}
        let Ok(all)=engines().lock()else{return false;};
        let Some(e)=all.get(&id)else{return false;};
        env.set_float_array_region(&out,0,&e.spectrum_values()).is_ok()
    })
}

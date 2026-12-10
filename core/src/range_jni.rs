//! Bounded JNI producer registry; no registry mutex is held during a reader wait.
use crate::range_buffer::{Claim,RangeBuffer,Work};
use jni::{JNIEnv,objects::{JObject,JLongArray,JByteArray},sys::{jlong,jint,jboolean}};
use std::{collections::HashMap,panic::{catch_unwind,AssertUnwindSafe},sync::{Arc,Mutex,OnceLock,atomic::{AtomicI64,Ordering}}};
const MAX_SESSIONS:usize=2;
static NEXT:AtomicI64=AtomicI64::new(1);
fn registry()->&'static Mutex<HashMap<i64,Arc<RangeBuffer>>>{
    static R:OnceLock<Mutex<HashMap<i64,Arc<RangeBuffer>>>>=OnceLock::new();
    R.get_or_init(||Mutex::new(HashMap::new()))
}
pub(crate) fn get(id:i64)->Option<Arc<RangeBuffer>>{registry().lock().ok()?.get(&id).cloned()}
fn create(total:u64,head:bool)->Option<i64>{
    let buffer=RangeBuffer::new(total,head)?;
    let mut map=registry().lock().ok()?;
    if map.len()>=MAX_SESSIONS{return None;}
    let id=NEXT.fetch_add(1,Ordering::Relaxed);
    if id<=0{return None;}
    map.insert(id,buffer);Some(id)
}
fn close(id:i64){
    let buffer=registry().lock().ok().and_then(|mut map|map.remove(&id));
    if let Some(b)=buffer{b.cancel();}
}
fn yes(f:impl FnOnce()->bool)->jboolean{u8::from(catch_unwind(AssertUnwindSafe(f)).unwrap_or(false))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_create(
    _env:JNIEnv,_obj:JObject,total:jlong,head:jboolean)->jlong{
    catch_unwind(AssertUnwindSafe(||if total<=0{-1}else{create(total as u64,head!=0).unwrap_or(-1)})).unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_claim(
    env:JNIEnv,_obj:JObject,id:jlong,out:JLongArray)->jint{
    catch_unwind(AssertUnwindSafe(||{
        let Some(b)=get(id)else{return -2;};
        if env.get_array_length(&out).ok()!=Some(4){return -2;}
        match b.claim(){
            Work::Wait=>0,Work::Done=>-1,
            Work::Fetch(c)=>{
                if env.set_long_array_region(&out,0,&[c.index as i64,c.start as i64,c.end as i64,c.token as i64]).is_ok(){1}
                else{b.retry(c);-2}
            }
        }
    })).unwrap_or(-2)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_publish(
    env:JNIEnv,_obj:JObject,id:jlong,index:jlong,start:jlong,end:jlong,token:jlong,data:JByteArray)->jboolean{
    yes(||{
        if index<0||index>8193||start<0||end<start||token<=0||end-start>=262144{return false;}
        if env.get_array_length(&data).ok()!=Some((end-start+1) as i32){return false;}
        let Some(b)=get(id)else{return false;};
        let Ok(bytes)=env.convert_byte_array(&data)else{return false;};
        b.publish(Claim{index:index as usize,start:start as u64,end:end as u64,token:token as u64},bytes)
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_alive(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||get(id).is_some_and(|b|b.is_alive()))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_promote(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||get(id).is_some_and(|b|b.enable_full_preload()))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_fail(
    _env:JNIEnv,_obj:JObject,id:jlong){
    let _=catch_unwind(AssertUnwindSafe(||{if let Some(b)=get(id){b.fail("HTTP range transport failed".into());}}));
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_close(
    _env:JNIEnv,_obj:JObject,id:jlong){let _=catch_unwind(AssertUnwindSafe(||close(id)));}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn bounded_registry_and_cancelled_handles(){
        let a=create(65536,true).unwrap();
        let b=create(65536,true).unwrap();
        assert!(create(1,true).is_none());
        let retained=get(a).unwrap();
        close(a);assert!(get(a).is_none());assert!(!retained.is_alive());
        let c=create(1,false).unwrap();assert_ne!(a,c);
        close(b);close(c);assert!(get(b).is_none());
    }
}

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
fn register(buffer:Arc<RangeBuffer>)->Option<i64>{
    let mut map=registry().lock().ok()?;
    if map.len()>=MAX_SESSIONS{return None;}
    let id=NEXT.fetch_add(1,Ordering::Relaxed);
    if id<=0{return None;}
    map.insert(id,buffer);Some(id)
}
fn create(total:u64,head:bool)->Option<i64>{
    RangeBuffer::new(total,head).and_then(register)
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
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_createSegments(
    _env:JNIEnv,_obj:JObject,count:jint,head:jboolean)->jlong{
    catch_unwind(AssertUnwindSafe(||{
        RangeBuffer::segmented(count as usize,head!=0).and_then(register).unwrap_or(-1)
    })).unwrap_or(-1)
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
        let Some(b)=get(id).filter(|buffer| buffer.total()>0)else{return false;};
        let Ok(bytes)=env.convert_byte_array(&data)else{return false;};
        b.publish(Claim{index:index as usize,start:start as u64,end:end as u64,token:token as u64},bytes)
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_publishSegment(
    env:JNIEnv,_obj:JObject,id:jlong,index:jlong,token:jlong,data:JByteArray,mpeg_ts:jboolean)->jboolean{
    yes(||{
        let Some(b)=get(id)else{return false;};
        if index<0||token<=0||!b.segment_count().is_some_and(|count| (index as usize)<count){return false;}
        let Ok(length)=env.get_array_length(&data)else{return false;};
        if length as usize>crate::range_buffer::MAX_SEGMENT_BYTES{return false;}
        let Ok(bytes)=env.convert_byte_array(&data)else{return false;};
        let bytes=if mpeg_ts!=0 && !bytes.is_empty(){
            let Ok(aac)=crate::hls::unpack_audio(&bytes)else{return false;};
            Vec::from(aac)
        }else{bytes};
        b.publish(Claim{index:index as usize,start:0,end:0,token:token as u64},bytes)
    })
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_alive(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||get(id).is_some_and(|b|b.is_alive()))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_promote(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||get(id).is_some_and(|b|b.enable_full_preload()))}
// Speculative preload readiness is scoped to a live handle. get() clones
// the Arc and releases the registry mutex before consulting the buffer.
fn head_ready(id:i64)->bool{get(id).is_some_and(|b|b.head_ready())}
fn complete(id:i64)->bool{get(id).is_some_and(|b|b.is_complete())}
fn warm_head(id:i64,wait_ms:i64)->bool{
    // Bounded wait for the preparation worker only, never the output worker.
    if !(0..=2000).contains(&wait_ms){return false;}
    get(id).is_some_and(|b|b.warm_head(std::time::Duration::from_millis(wait_ms as u64)))
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_headReady(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||head_ready(id))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_isComplete(
    _env:JNIEnv,_obj:JObject,id:jlong)->jboolean{yes(||complete(id))}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_warmHead(
    _env:JNIEnv,_obj:JObject,id:jlong,wait_ms:jlong)->jboolean{yes(||warm_head(id,wait_ms))}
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
        assert!(!head_ready(a));assert!(!complete(a));
        assert!(!warm_head(a,0));
        assert!(!warm_head(a,-1));assert!(!warm_head(a,2001));
        let Work::Fetch(claim)=retained.claim()else{panic!("missing head claim");};
        assert!(retained.publish(claim,vec![0;65536]));
        assert!(head_ready(a));assert!(complete(a));assert!(warm_head(a,0));
        assert!(!head_ready(b));assert!(!complete(b));
        let other=b;
        let waiter=std::thread::spawn(move||warm_head(other,2000));
        close(b);
        assert!(!waiter.join().unwrap());
        close(a);assert!(get(a).is_none());assert!(!retained.is_alive());
        assert!(!head_ready(a));assert!(!complete(a));assert!(!warm_head(a,0));
        // A closed handle must not resolve to a newly created buffer.
        assert!(!head_ready(b));assert!(!warm_head(b,0));
        let c=create(1,false).unwrap();assert_ne!(a,c);
        let d=create(42,true).unwrap();
        assert!(create(1,true).is_none());
        let current=get(d).unwrap();
        let Work::Fetch(claim)=current.claim()else{panic!("missing short-source claim");};
        assert!(current.publish(claim,vec![0;42]));
        assert!(head_ready(d));assert!(complete(d));
        current.fail("invalid range".into());
        assert!(!head_ready(d));assert!(!complete(d));assert!(!warm_head(d,0));
        close(d);close(c);assert!(get(b).is_none());
    }
}

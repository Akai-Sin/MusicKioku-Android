//! Android metadata adapter. The original desktop shuffle owns the permutation.
use crate::{desktop_shuffle,model::{Link,Track}};
use jni::{JNIEnv,objects::{JObject,JObjectArray,JString,JIntArray},sys::jboolean};
use std::panic::{catch_unwind,AssertUnwindSafe};
#[derive(Default)]
struct IndexedTrack{index:i32,track:Track}
fn text(env:&mut JNIEnv,arr:&JObjectArray,i:i32)->Option<String>{
    let obj=env.get_object_array_element(arr,i).ok()?;
    if obj.is_null(){return Some(String::new());}
    let s=JString::from(obj);
    let value=String::from(env.get_string(&s).ok()?);
    env.delete_local_ref(s).ok()?;
    if value.len()>4096{return None;}
    Some(value)
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeShuffle_order(
    mut env:JNIEnv,_obj:JObject,artists:JObjectArray,albums:JObjectArray,out:JIntArray)->jboolean{
    catch_unwind(AssertUnwindSafe(||{
        let Some(n)=env.get_array_length(&artists).ok()else{return false;};
        if !(1..=20000).contains(&n)||env.get_array_length(&albums).ok()!=Some(n)||env.get_array_length(&out).ok()!=Some(n){return false;}
        let mut v=Vec::with_capacity(n as usize);
        let mut total=0usize;
        for i in 0..n{
            let Some(a)=text(&mut env,&artists,i)else{return false;};
            let Some(b)=text(&mut env,&albums,i)else{return false;};
            total+=a.len()+b.len();
            if total>8*1024*1024{return false;}
            let track=Track{artists:if a.trim().is_empty(){vec![]}else{vec![Link{name:a,id:None}]},
                album:if b.trim().is_empty(){None}else{Some(Link{name:b,id:None})},..Default::default()};
            v.push(IndexedTrack{index:i,track});
        }
        let (before,rest)=v.split_at_mut(1);
        desktop_shuffle::shuffle(rest,before,|t|&t.track);
        let order:Vec<i32>=v.iter().map(|t|t.index).collect();
        env.set_int_array_region(&out,0,&order).is_ok()
    })).unwrap_or(false) as jboolean
}

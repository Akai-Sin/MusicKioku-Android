//! Bounded Android adapter for the unmodified desktop diversity_interleave.
use crate::{mix::diversity_interleave,model::{Link,Track}};
use jni::{JNIEnv,objects::{JObject,JObjectArray,JString,JIntArray},sys::{jint,jboolean}};
use std::{collections::HashMap,panic::{catch_unwind,AssertUnwindSafe}};

const MAX_ROWS:usize=20_001; // seed + candidates
const MAX_POOLS:usize=64;
const MAX_RESULT:usize=1000;
const MAX_TEXT_BYTES:usize=4096;
const MAX_TOTAL_TEXT:usize=8*1024*1024;

fn text(env:&mut JNIEnv,arr:&JObjectArray,i:i32)->Option<String>{
    let obj=env.get_object_array_element(arr,i).ok()?;
    if obj.is_null(){return Some(String::new());}
    let s=JString::from(obj);
    let value=String::from(env.get_string(&s).ok()?);
    env.delete_local_ref(s).ok()?;
    (value.len()<=MAX_TEXT_BYTES).then_some(value)
}

fn track(id:String,title:String,artist:String)->Track{
    Track{id,title,artists:if artist.trim().is_empty(){vec![]}else{vec![Link{name:artist,id:None}]},..Default::default()}
}

// The first row is the seed. Exclusive pool endpoints preserve provider
// ordering and empty pools. Return source row indices, never synthetic IDs.
fn mix_indices(rows:Vec<Track>,ends:&[i32],focus:bool,limit:usize)->Option<Vec<i32>>{
    if rows.is_empty()||rows.len()>MAX_ROWS||ends.len()>MAX_POOLS||limit>MAX_RESULT{return None;}
    let mut prev=1usize;
    for &end in ends{
        let end=usize::try_from(end).ok()?;
        if end<prev||end>rows.len(){return None;}
        prev=end;
    }
    if prev!=rows.len(){return None;}
    let mut original=HashMap::new();
    for (i,t) in rows.iter().enumerate().skip(1){
        if !t.id.is_empty()&&!t.title.trim().is_empty(){
            original.entry(t.id.clone()).or_insert(i as i32);
        }
    }
    let mut iter=rows.into_iter();
    let seed=iter.next()?;
    let mut start=1usize;
    let mut pools=Vec::with_capacity(ends.len());
    for &end in ends{
        let end=end as usize;
        pools.push(iter.by_ref().take(end-start).collect());
        start=end;
    }
    diversity_interleave(&seed,pools,focus,limit).into_iter()
        .map(|t|original.get(&t.id).copied()).collect()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeQueueMix_mix(
    mut env:JNIEnv,_obj:JObject,ids:JObjectArray,titles:JObjectArray,artists:JObjectArray,
    ends:JIntArray,focus:jboolean,out:JIntArray)->jint{
    catch_unwind(AssertUnwindSafe(||{
        let n=env.get_array_length(&ids).ok()?;
        let k=env.get_array_length(&ends).ok()?;
        let limit=env.get_array_length(&out).ok()?;
        if !(1..=MAX_ROWS as i32).contains(&n)||!(0..=MAX_POOLS as i32).contains(&k)||
            !(0..=MAX_RESULT as i32).contains(&limit)||
            env.get_array_length(&titles).ok()!=Some(n)||env.get_array_length(&artists).ok()!=Some(n){return None;}
        let mut endpoints=vec![0;k as usize];
        env.get_int_array_region(&ends,0,&mut endpoints).ok()?;
        let mut rows=Vec::with_capacity(n as usize);
        let mut bytes=0usize;
        for i in 0..n{
            let id=text(&mut env,&ids,i)?;
            let title=text(&mut env,&titles,i)?;
            let artist=text(&mut env,&artists,i)?;
            bytes+=id.len()+title.len()+artist.len();
            if bytes>MAX_TOTAL_TEXT{return None;}
            rows.push(track(id,title,artist));
        }
        let indices=mix_indices(rows,&endpoints,focus!=0,limit as usize)?;
        env.set_int_array_region(&out,0,&indices).ok()?;
        Some(indices.len() as i32)
    })).ok().flatten().unwrap_or(-1)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn song(id:&str,title:&str,artist:&str)->Track{track(id.into(),title.into(),artist.into())}
    fn fixture()->Vec<Track>{
        vec![song("s","Midnight","A"),song("s","Midnight","A"),song("a","Alpha","A"),
            song("b","Beta","A"),song("c","Gamma","B"),song("x","MIDNIGHT","a"),
            song("d","Delta","C"),song("c","Gamma","B")]
    }
    #[test]fn matches_original_pools_and_identity(){
        let rows=fixture();
        let expected=diversity_interleave(&rows[0],vec![rows[1..5].to_vec(),rows[5..].to_vec()],false,30);
        let out=mix_indices(rows.clone(),&[5,8],false,30).unwrap();
        assert_eq!(out.iter().map(|&i|rows[i as usize].clone()).collect::<Vec<_>>(),expected);
        assert_eq!(out.len(),4);
        assert!(out.iter().all(|&i|i!=0&&i!=1&&i!=5&&i!=7));
        let focused=mix_indices(rows,&[5,8],true,2).unwrap();
        assert_eq!(focused,vec![2,6]);
    }
    #[test]fn rejects_malformed_pool_boundaries(){
        for ends in [&[0,8][..],&[5,4,8],&[5,9],&[5],&[-1,8]]{
            assert!(mix_indices(fixture(),ends,false,30).is_none());
        }
        assert!(mix_indices(fixture(),&[8],false,MAX_RESULT+1).is_none());
        assert_eq!(mix_indices(fixture(),&[1,8,8],false,0).unwrap(),Vec::<i32>::new());
        assert_eq!(mix_indices(vec![song("s","Seed","A")],&[],false,30).unwrap(),Vec::<i32>::new());
    }
    #[test]fn ignores_invalid_rows_and_keeps_original_candidate_index(){
        let rows=vec![song("s","Seed","A"),song("a"," ","B"),song("a","Alpha","B"),
            song("","Other","C"),song("a","Duplicate","D")];
        assert_eq!(mix_indices(rows,&[5],false,10).unwrap(),vec![2]);
    }
}

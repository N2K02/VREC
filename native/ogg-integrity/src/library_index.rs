//! Immutable app-owned library indices. Only numeric timestamps, durations,
//! sizes and filter bits cross JNI; no paths, identities, names or text.
//! Stable tie order is the exact input order, including signed i64 extrema.
use jni_sys::{jint,jintArray,jlongArray,jobject,JNIEnv};
const MAX_ROWS:usize=16384;
const FIELDS:usize=3;
const ORDERS:usize=4;
const MASK:i32=31;

fn zeroed<T:Copy>(len:usize,value:T)->Option<Vec<T>>{
    let mut v=Vec::new();
    v.try_reserve_exact(len).ok()?;
    v.resize(len,value);
    Some(v)
}

fn rankings(keys:&[i64],out:&mut [i32])->Option<()>{
    if keys.len()%FIELDS!=0{return None;}
    let n=keys.len()/FIELDS;
    if n>MAX_ROWS||out.len()!=n*ORDERS{return None;}
    for (kind,order) in out.chunks_mut(n.max(1)).enumerate(){
        let col=match kind{0|1=>0,2=>1,3=>2,_=>return None};
        for (i,slot) in order.iter_mut().enumerate(){*slot=i as i32;}
        order.sort_unstable_by(|&a,&b|{
            let ka=keys[a as usize*FIELDS+col];let kb=keys[b as usize*FIELDS+col];
            (if kind==1{ka.cmp(&kb)}else{kb.cmp(&ka)}).then(a.cmp(&b))
        });
    }
    Some(())
}

fn filter(order:&[i32],flags:&[i32],required:i32,out:&mut[i32])->Option<usize>{
    let n=order.len();
    if n>MAX_ROWS||flags.len()!=n||out.len()!=n||
        (required!=0&&(![1,2,4,8,16].contains(&required)))||
        flags.iter().any(|&f|f<0||f&MASK!=f){return None;}
    let mut seen=zeroed(n,false)?;
    let mut used=0;
    for &id in order{
        let i=usize::try_from(id).ok()?;
        let mark=seen.get_mut(i)?;
        if *mark{return None;}
        *mark=true;
        if required==0||flags[i]&required!=0{
            out[used]=id;used+=1;
        }
    }
    Some(used)
}

/// SAFETY: exact bounded primitive arrays supplied by JNI. No pins/outliving
/// borrows; every allocation is fallible and checked before accessing Java.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_ui_NativeRecordingLibraryIndex_rankNative(
    env:*mut JNIEnv,_:jobject,keys:jlongArray,output:jintArray
)->jint{
    if env.is_null()||keys.is_null()||output.is_null(){return -1;}
    let table=unsafe{&(**env).v1_2};
    let len=unsafe{(table.GetArrayLength)(env,keys)};
    let out_len=unsafe{(table.GetArrayLength)(env,output)};
    if unsafe{(table.ExceptionCheck)(env)}||len<0||len as usize>MAX_ROWS*FIELDS||
        len as usize%FIELDS!=0||out_len!=len/FIELDS as jint*ORDERS as jint{return -1;}
    let Some(mut k)=zeroed(len as usize,0i64)else{return -1;};
    let Some(mut o)=zeroed(out_len as usize,0i32)else{return -1;};
    if len>0{unsafe{(table.GetLongArrayRegion)(env,keys,0,len,k.as_mut_ptr())};}
    if unsafe{(table.ExceptionCheck)(env)}||rankings(&k,&mut o).is_none(){return -1;}
    if out_len>0{unsafe{(table.SetIntArrayRegion)(env,output,0,out_len,o.as_ptr())};}
    if unsafe{(table.ExceptionCheck)(env)}{-1}else{out_len}
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_ui_NativeRecordingLibraryIndex_filterNative(
    env:*mut JNIEnv,_:jobject,order:jintArray,flags:jintArray,required:jint,output:jintArray
)->jint{
    if env.is_null()||order.is_null()||flags.is_null()||output.is_null(){return -1;}
    let table=unsafe{&(**env).v1_2};
    let len=unsafe{(table.GetArrayLength)(env,order)};
    let f_len=unsafe{(table.GetArrayLength)(env,flags)};
    let o_len=unsafe{(table.GetArrayLength)(env,output)};
    if unsafe{(table.ExceptionCheck)(env)}||len<0||len as usize>MAX_ROWS||f_len!=len||o_len!=len{return -1;}
    let Some(mut ids)=zeroed(len as usize,0i32)else{return -1;};
    let Some(mut masks)=zeroed(len as usize,0i32)else{return -1;};
    let Some(mut out)=zeroed(len as usize,0i32)else{return -1;};
    if len>0{
        unsafe{(table.GetIntArrayRegion)(env,order,0,len,ids.as_mut_ptr())};
        if unsafe{(table.ExceptionCheck)(env)}{return -1;}
        unsafe{(table.GetIntArrayRegion)(env,flags,0,len,masks.as_mut_ptr())};
    }
    if unsafe{(table.ExceptionCheck)(env)}{return -1;}
    let Some(count)=filter(&ids,&masks,required,&mut out)else{return -1;};
    if count>0{unsafe{(table.SetIntArrayRegion)(env,output,0,count as jint,out.as_ptr())};}
    if unsafe{(table.ExceptionCheck)(env)}{-1}else{count as jint}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_stable_order_with_extrema(){
        let keys=[i64::MIN,4,7,i64::MAX,4,6,i64::MAX,0,7];
        let mut out=[0;12];
        assert_eq!(rankings(&keys,&mut out),Some(()));
        assert_eq!(out,[1,2,0,0,1,2,0,1,2,0,2,1]);
    }
    #[test]
    fn overlapping_filter_bits_and_no_reordering(){
        let mut out=[0;4];
        assert_eq!(filter(&[3,0,1,2],&[1|4,2,4,1|8],1,&mut out),Some(2));
        assert_eq!(&out[..2],&[3,0]);
        assert_eq!(filter(&[3,0,1,2],&[1|4,2,4,1|8],4,&mut out),Some(2));
        assert_eq!(&out[..2],&[0,2]);
        assert_eq!(filter(&[3,0,1,2],&[1|4,2,4,1|8],0,&mut out),Some(4));
        assert_eq!(out,[3,0,1,2]);
    }
    #[test]
    fn malformed_dimensions_duplicate_and_unknown_mask_rejected(){
        assert_eq!(rankings(&[],&mut []),Some(()));
        assert_eq!(rankings(&[1,2],&mut [0;4]),None);
        assert_eq!(rankings(&[1,2,3],&mut [0;3]),None);
        assert_eq!(filter(&[0,0],&[1,2],0,&mut[0;2]),None);
        assert_eq!(filter(&[-1,0],&[1,2],0,&mut[0;2]),None);
        assert_eq!(filter(&[1,0],&[1,32],0,&mut[0;2]),None);
        assert_eq!(filter(&[1,0],&[1,2],3,&mut[0;2]),None);
        assert_eq!(filter(&[],&[],0,&mut[]),Some(0));
    }
}

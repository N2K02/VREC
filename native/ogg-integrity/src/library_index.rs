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
    if n==0{return Some(());}
    let (newest,rest)=out.split_at_mut(n);
    let (oldest,rest)=rest.split_at_mut(n);
    for (col,order) in core::iter::once((0,&mut *newest)).chain(rest.chunks_mut(n).enumerate().map(|(i,o)|(i+1,o))){
        for (i,slot) in order.iter_mut().enumerate(){*slot=i as i32;}
        order.sort_unstable_by(|&a,&b|{
            let ka=keys[a as usize*FIELDS+col];let kb=keys[b as usize*FIELDS+col];
            kb.cmp(&ka).then(a.cmp(&b))
        });
    }
    // Oldest is the reverse sequence of timestamp groups, not a reverse
    // of individual IDs: equal timestamps must retain original input order.
    let mut end=n;
    let mut written=0;
    while end>0{
        let stamp=keys[newest[end-1] as usize*FIELDS];
        let mut start=end-1;
        while start>0&&keys[newest[start-1] as usize*FIELDS]==stamp{start-=1;}
        oldest[written..written+end-start].copy_from_slice(&newest[start..end]);
        written+=end-start;
        end=start;
    }
    Some(())
}

fn filter(order:&[i32],flags:&[i32],required:i32,out:&mut[i32])->Option<usize>{
    let n=order.len();
    if n>MAX_ROWS||flags.len()!=n||out.len()!=n||
        (required!=0&&(![1,2,4,8,16].contains(&required)))||
        flags.iter().any(|&f|f<0||f&MASK!=f){return None;}
    // Fixed 2 KiB bitset instead of one heap byte per candidate.
    let mut seen=[0u64;MAX_ROWS/64];
    let mut used=0;
    for &id in order{
        let i=usize::try_from(id).ok()?;
        if i>=n{return None;}
        let bit=1u64<<(i%64);
        let word=&mut seen[i/64];
        if *word&bit!=0{return None;}
        *word|=bit;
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
    // Prior four-sort reference: compare every result, including stable ties.
    fn reference_rankings(keys:&[i64],out:&mut [i32])->Option<()>{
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
    #[test]
    fn grouped_timestamp_order_matches_four_sorts(){
        let mut seed=91u64;
        for n in [0,1,2,3,63,64,65,127,128,255,1024,MAX_ROWS]{
            for mode in 0..6{
                let mut keys=Vec::with_capacity(n*FIELDS);
                for i in 0..n{
                    seed=seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                    let timestamp=match mode{
                        0=>0,1=>i as i64,2=>-(i as i64),
                        3=>if i%2==0{i64::MIN}else{i64::MAX},
                        4=>(seed%19) as i64,_=>seed as i64
                    };
                    keys.extend([timestamp,(seed%31) as i64,(seed>>32) as i64]);
                }
                let mut actual=vec![0;n*ORDERS];
                let mut expected=actual.clone();
                assert_eq!(rankings(&keys,&mut actual),reference_rankings(&keys,&mut expected));
                assert_eq!(actual,expected,"n={n} mode={mode}");
            }
        }
    }
    #[test]
    fn bitset_checks_boundaries_and_preserves_exact_filter_order(){
        for n in [0,1,63,64,65,127,128,MAX_ROWS]{
            let order:Vec<i32>=(0..n as i32).rev().collect();
            let flags:Vec<i32>=(0..n).map(|i|(i%32) as i32).collect();
            for required in [0,1,2,4,8,16]{
                let expected:Vec<i32>=order.iter().copied().filter(|&i|required==0||flags[i as usize]&required!=0).collect();
                let mut out=vec![-1;n];
                assert_eq!(filter(&order,&flags,required,&mut out),Some(expected.len()));
                assert_eq!(&out[..expected.len()],expected.as_slice());
                assert!(out[expected.len()..].iter().all(|&v|v==-1));
            }
            if n>1{
                let mut duplicate=order.clone();duplicate[n-1]=duplicate[0];
                assert_eq!(filter(&duplicate,&flags,0,&mut vec![0;n]),None);
                let mut invalid=order.clone();invalid[n-1]=n as i32;
                assert_eq!(filter(&invalid,&flags,0,&mut vec![0;n]),None);
            }
        }
    }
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

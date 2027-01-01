package com.vrec.app.ui;

import java.util.Arrays;
import java.util.Random;

public final class NativeRecordingLibraryIndex {
    private native int rankNative(long[] keys,int[] output);
    private native int filterNative(int[] order,int[] flags,int required,int[] output);
    private static int[] reference(long[] keys,int kind){
        Integer[] idx=new Integer[keys.length/3];for(int i=0;i<idx.length;i++)idx[i]=i;
        int col=kind<2?0:kind==2?1:2;
        Arrays.sort(idx,(a,b)->{
            int cmp=kind==1?Long.compare(keys[3*a+col],keys[3*b+col]):
                Long.compare(keys[3*b+col],keys[3*a+col]);
            return cmp==0?Integer.compare(a,b):cmp;
        });
        return Arrays.stream(idx).mapToInt(i->i).toArray();
    }
    private void parity(long[] keys,int[] masks){
        int n=masks.length;int[] order=new int[4*n];
        if(rankNative(keys,order)!=order.length)throw new AssertionError("rank length");
        for(int k=0;k<4;k++){
            int[] ranked=Arrays.copyOfRange(order,k*n,(k+1)*n);
            if(!Arrays.equals(reference(keys,k),ranked))throw new AssertionError("order parity "+k);
            for(int mask:new int[]{0,1,2,4,8,16}){
                int[] out=new int[n];int count=filterNative(ranked,masks,mask,out);
                int[] expected=Arrays.stream(ranked).filter(i->mask==0||(masks[i]&mask)!=0).toArray();
                if(count!=expected.length||!Arrays.equals(expected,Arrays.copyOf(out,count)))
                    throw new AssertionError("filter parity");
            }
        }
    }
    public static void main(String[] args){
        System.loadLibrary("vrec_ogg_integrity");
        NativeRecordingLibraryIndex t=new NativeRecordingLibraryIndex();
        Random rng=new Random(2027);
        for(int i=0;i<300;i++){
            int n=rng.nextInt(500);long[] keys=new long[n*3];int[] flags=new int[n];
            for(int j=0;j<keys.length;j++)keys[j]=switch(rng.nextInt(7)){
                case 0->Long.MAX_VALUE;case 1->Long.MIN_VALUE;case 2->rng.nextLong();default->rng.nextInt(6);
            };
            for(int j=0;j<n;j++)flags[j]=rng.nextInt(32);
            t.parity(keys,flags);
        }
        if(t.rankNative(new long[2],new int[4])!=-1||t.rankNative(new long[3],new int[3])!=-1||
                t.rankNative(new long[16385*3],new int[16385*4])!=-1||
                t.filterNative(new int[]{0,0},new int[]{1,2},1,new int[2])!=-1||
                t.filterNative(new int[]{0},new int[]{32},0,new int[1])!=-1)
            throw new AssertionError("malformed JNI accepted");
        int n=10000;long[] keys=new long[n*3];int[] flags=new int[n];
        for(int i=0;i<keys.length;i++)keys[i]=rng.nextLong();
        for(int i=0;i<n;i++)flags[i]=rng.nextInt(32);
        t.parity(keys,flags);
        long[] jvm=new long[24],rust=new long[24];int[] out=new int[n*4];
        for(int i=0;i<32;i++){
            long a=System.nanoTime();
            int[][] reference=new int[4][];
            for(int k=0;k<4;k++)reference[k]=reference(keys,k);
            long b=System.nanoTime();
            if(t.rankNative(keys,out)!=out.length)throw new AssertionError("benchmark rank");
            long c=System.nanoTime();
            for(int k=0;k<4;k++)if(!Arrays.equals(reference[k],Arrays.copyOfRange(out,n*k,n*(k+1))))throw new AssertionError("benchmark parity");
            if(i>=8){jvm[i-8]=b-a;rust[i-8]=c-b;}
        }
        Arrays.sort(jvm);Arrays.sort(rust);
        System.out.println("Library index 300 randomized JNI parity cases, 10000-row host four-rank median managed "+jvm[12]+"ns Rust "+rust[12]+"ns; not energy or physical-device claim");
    }
}

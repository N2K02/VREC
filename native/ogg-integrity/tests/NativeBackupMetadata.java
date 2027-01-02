package com.vrec.app.backup;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

public final class NativeBackupMetadata {
    private native int envelopeNative(byte[] bytes,int length);
    private static int reference(byte[] bytes,int length) {
        if(length<0 || length>256*1024 || length>bytes.length) return 2;
        int nesting=0; boolean quoted=false,escaped=false;
        for(int i=0;i<length;i++){
            char value=(char)bytes[i];
            if(quoted){
                if(escaped) escaped=false;
                else if(value=='\\') escaped=true;
                else if(value=='"') quoted=false;
            } else {
                if(value=='"') quoted=true;
                else if(value=='{'||value=='['){if(++nesting>32)return 1;}
                else if(value=='}'||value==']'){if(--nesting<0)return 2;}
                else if(!(",:+-.0123456789eEtrufalsn \t\r\n".indexOf(value)>=0))return 2;
            }
        }
        return nesting!=0||quoted ? 2:0;
    }
    private void parity(byte[] bytes,int length){
        int expected=reference(bytes,length),actual=envelopeNative(bytes,length);
        if(expected!=actual)throw new AssertionError("status mismatch: "+expected+" != "+actual);
    }
    public static void main(String[] args){
        System.loadLibrary("vrec_ogg_integrity");
        NativeBackupMetadata t=new NativeBackupMetadata();
        Random random=new Random(4177L);
        for(String text:new String[]{"{}", "{\"text\":\"😀 [ {} \\\" quote\"}",
                "[".repeat(32)+"]".repeat(32), "[".repeat(33), "{/*x*/}", "{'x':1}", "{]", "\"unterminated", ""}){
            byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
            for(int length=0;length<=bytes.length;length++)t.parity(bytes,length);
        }
        for(int i=0;i<2000;i++){
            byte[] bytes=new byte[random.nextInt(4096)];
            random.nextBytes(bytes);
            if(i%2==0 && bytes.length>=2){ bytes[0]='"'; bytes[bytes.length-1]='"'; }
            t.parity(bytes,random.nextInt(bytes.length+1));
        }
        byte[] maximum=("\""+"x".repeat(256*1024-2)+"\"").getBytes(StandardCharsets.US_ASCII);
        t.parity(maximum,maximum.length);
        t.parity(maximum,maximum.length+1);
        t.parity(maximum,-1);
        // Receipt of a native result must never mutate the caller's input.
        byte[] copy=maximum.clone(); t.parity(maximum,maximum.length);
        if(!Arrays.equals(copy,maximum))throw new AssertionError("metadata mutated");
        long[] managed=new long[48],nativeTimes=new long[48]; int sum=0;
        for(int i=0;i<64;i++){
            long a=System.nanoTime(); int first=(i%2==0)?reference(maximum,maximum.length):t.envelopeNative(maximum,maximum.length);
            long b=System.nanoTime(); int second=(i%2==0)?t.envelopeNative(maximum,maximum.length):reference(maximum,maximum.length);
            long c=System.nanoTime(); sum+=first+second;
            if(i>=16){managed[i-16]=(i%2==0)?b-a:c-b;nativeTimes[i-16]=(i%2==0)?c-b:b-a;}
        }
        if(sum!=0)throw new AssertionError("benchmark status");
        Arrays.sort(managed); Arrays.sort(nativeTimes);
        System.out.println("Backup metadata JNI parity (2000 synthetic mutations + boundaries); 256KiB host median managed "+managed[24]+"ns, native "+nativeTimes[24]+"ns");
    }
}

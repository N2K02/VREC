package com.vrec.app.transcript;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;

/** Exercises actual exact JNI symbols with original-equivalent synthetic PCM only. */
public final class NativePcmProcessing {
    static { System.loadLibrary("vrec_ogg_integrity"); }
    private native float[] resampleNative(ByteBuffer buffer, int offset, int size, int code,
        int rate, int channels, float[] held, long heldStart, long next, float[] tail, long[] state);
    private native float peakNative(ByteBuffer buffer, int offset, int size, int code);
    private static final int RATE=16000;
    private static void require(boolean ok,String message){ if(!ok)throw new AssertionError(message); }
    private static void equal(float[] a,float[] b){
        require(b!=null && a.length==b.length,"sample count");
        for(int i=0;i<a.length;i++)
            require(Float.floatToIntBits(a[i])==Float.floatToIntBits(b[i]) || Math.abs(a[i]-b[i])<=0.000001f,"sample mismatch");
    }
    private static ByteBuffer pcm(Random rng,int frames,int channels,boolean floating,int offset,boolean odd){
        int width=floating?4:2;
        int bytes=frames*channels*width+(odd?1:0);
        ByteBuffer b=ByteBuffer.allocateDirect(offset+bytes+3).order(ByteOrder.LITTLE_ENDIAN);
        b.position(offset);
        for(int i=0;i<frames*channels;i++){
            short value=(short)rng.nextInt(65536);
            if(floating)b.putFloat(value/32768f);else b.putShort(value);
        }
        if(odd)b.put((byte)7);
        b.limit(offset+bytes);b.position(0);
        return b;
    }

    /** Mirrors legacy RecordingAudio + SpeechSamples, with identical chunks/state. */
    static final class Managed {
        final int rate,channels; final double step;
        float[] held=new float[0];long start=0,next=0;
        Managed(int rate,int channels){this.rate=rate;this.channels=channels;step=(double)rate/RATE;}
        float[] add(ByteBuffer bytes,int offset,int size,boolean floating){
            ByteBuffer data=bytes.duplicate();data.position(offset);data.limit(offset+size);
            data=data.slice().order(ByteOrder.LITTLE_ENDIAN);
            float[] samples;
            if(floating){var f=data.asFloatBuffer();samples=new float[f.remaining()];f.get(samples);}
            else {var shorts=data.asShortBuffer();samples=new float[shorts.remaining()];for(int i=0;i<samples.length;i++)samples[i]=shorts.get(i)/32768f;}
            int frames=samples.length/channels;
            float[] mono=new float[held.length+frames];System.arraycopy(held,0,mono,0,held.length);
            for(int frame=0;frame<frames;frame++){
                float sum=0;for(int c=0;c<channels;c++)sum+=samples[frame*channels+c];
                mono[held.length+frame]=sum/channels;
            }
            if(rate==RATE){held=new float[0];return mono;}
            long available=start+mono.length;float[] out=new float[Math.max(0,(int)(available/step-next))+1];int written=0;
            while(true){
                double from=next*step,to=from+Math.max(step,1.0);
                if(to+1>available||written==out.length)break;
                if(step>1){
                    double sum=0,position=from;
                    while(position<to){
                        long idx=(long)position;double end=Math.min(to,idx+1.0);
                        sum+=mono[(int)(idx-start)]*(end-position);position=end;
                    }
                    out[written++]=(float)(sum/(to-from));
                }else{
                    long idx=(long)from;float part=(float)(from-idx);
                    out[written++]=mono[(int)(idx-start)]*(1-part)+mono[(int)(idx-start)+1]*part;
                }
                next++;
            }
            long keep=Math.max(start,Math.min(available,(long)(next*step)));
            held=Arrays.copyOfRange(mono,(int)(keep-start),mono.length);start=keep;
            return Arrays.copyOf(out,written);
        }
    }
    final class Native {
        final int rate,channels; float[] held=new float[0];long start=0,next=0;
        final float[] tail=new float[32]; final long[] state=new long[3];
        Native(int rate,int channels){this.rate=rate;this.channels=channels;}
        float[] add(ByteBuffer b,int offset,int size,boolean floating){
            float[] out=resampleNative(b,offset,size,floating?1:0,rate,channels,held,start,next,tail,state);
            require(out!=null,"native rejected supported PCM");
            held=Arrays.copyOf(tail,(int)state[2]);start=state[0];next=state[1];return out;
        }
    }
    private static float managedPeak(ByteBuffer b,int offset,int size,boolean floating){
        ByteBuffer data=b.duplicate();data.position(offset);data.limit(offset+size);data=data.slice().order(ByteOrder.LITTLE_ENDIAN);
        float peak=0;
        if(floating){var f=data.asFloatBuffer();int step=Math.max(1,f.remaining()/256);
            while(f.hasRemaining()){peak=Math.max(peak,Math.min(1f,Math.abs(f.get())));f.position(Math.min(f.limit(),f.position()+step-1));}}
        else{var s=data.asShortBuffer();int step=Math.max(1,s.remaining()/256);
            while(s.hasRemaining()){peak=Math.max(peak,Math.abs((int)s.get())/32768f);s.position(Math.min(s.limit(),s.position()+step-1));}}
        return peak;
    }
    void parity(){
        Random rng=new Random(12345);
        for(int rate:new int[]{8000,11025,16000,22050,44100,48000,192000})
            for(int channels:new int[]{1,2,3,8})
                for(boolean floating:new boolean[]{false,true}){
                    Managed old=new Managed(rate,channels);Native rust=new Native(rate,channels);
                    for(int i=0;i<120;i++){
                        int offset=i%5;ByteBuffer b=pcm(rng,1+rng.nextInt(300),channels,floating,offset,i%2==0);
                        int size=b.limit()-offset;
                        equal(old.add(b,offset,size,floating),rust.add(b,offset,size,floating));
                        equal(old.held,rust.held);require(old.start==rust.start&&old.next==rust.next,"stream state");
                        require(managedPeak(b,offset,size,floating)==peakNative(b,offset,size,floating?1:0),"waveform peak");
                    }
                }
        ByteBuffer good=pcm(rng,200,2,false,0,false);
        float[] none=new float[0],tail=new float[32];long[] state={17,23,31};
        require(resampleNative(ByteBuffer.allocate(32),0,32,0,48000,2,none,0,0,tail,state)==null,"heap");
        require(resampleNative(good,-1,10,0,48000,2,none,0,0,tail,state)==null,"offset");
        require(resampleNative(good,0,Integer.MAX_VALUE,0,48000,2,none,0,0,tail,state)==null,"size");
        require(resampleNative(good,0,4,2,48000,2,none,0,0,tail,state)==null,"encoding");
        require(resampleNative(good,0,4,0,0,2,none,0,0,tail,state)==null,"rate");
        require(resampleNative(good,0,4,0,48000,0,none,0,0,tail,state)==null,"channels");
        require(resampleNative(good,0,4,0,48000,2,none,Long.MAX_VALUE,0,tail,state)==null,"position");
        require(resampleNative(good,0,4,0,48000,2,new float[33],0,0,tail,state)==null,"held cap");
        require(resampleNative(good,0,4,0,48000,2,none,0,0,new float[31],state)==null,"tail cap");
        require(Arrays.equals(state,new long[]{17,23,31}),"rejection changed state");
        ByteBuffer nan=ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);nan.putFloat(Float.NaN);
        require(resampleNative(nan,0,4,1,16000,1,none,0,0,tail,state)==null,"nonfinite");
        require(peakNative(nan,0,4,1)<0,"nonfinite peak");
        require(peakNative(good,0,Integer.MAX_VALUE,0)<0,"peak size");
        System.out.println("Synthetic native PCM resampler/waveform parity and malformed state passed");
    }

    static final class Sample {
        long nanos,bytes;double checksum;
        Sample(long t,long b,double c){nanos=t;bytes=b;checksum=c;}
    }
    private static long allocated(){
        var bean=ManagementFactory.getThreadMXBean();
        if(bean instanceof com.sun.management.ThreadMXBean b && b.isThreadAllocatedMemorySupported())
            return b.getThreadAllocatedBytes(Thread.currentThread().getId());
        return -1;
    }
    Sample run(ByteBuffer[] buffers,boolean useNative,boolean floating,int rate,int channels,int loops,boolean peaks){
        Managed old=new Managed(rate,channels);Native rust=new Native(rate,channels);
        double checksum=0;long before=allocated(),start=System.nanoTime();
        for(int i=0;i<loops;i++)for(ByteBuffer b:buffers){
            if(peaks){checksum+=useNative?peakNative(b,0,b.limit(),floating?1:0):managedPeak(b,0,b.limit(),floating);}
            else {float[] result=useNative?rust.add(b,0,b.limit(),floating):old.add(b,0,b.limit(),floating);
                if(result.length>0)checksum+=result[0]+result[result.length-1]+result.length;}
        }
        long after=allocated(),time=System.nanoTime()-start;
        return new Sample(time,before<0||after<0?-1:after-before,checksum);
    }
    void bench(boolean floating,int rate,int channels,boolean peaks){
        Random rng=new Random(42);
        ByteBuffer[] b=new ByteBuffer[48];for(int i=0;i<b.length;i++)b[i]=pcm(rng,rate/50,channels,floating,0,false);
        run(b,false,floating,rate,channels,8,peaks);run(b,true,floating,rate,channels,8,peaks);
        long[] oldTimes=new long[5],rustTimes=new long[5],oldBytes=new long[5],rustBytes=new long[5];
        for(int i=0;i<5;i++){
            Sample a,c;if(i%2==0){a=run(b,false,floating,rate,channels,25,peaks);c=run(b,true,floating,rate,channels,25,peaks);}
            else{c=run(b,true,floating,rate,channels,25,peaks);a=run(b,false,floating,rate,channels,25,peaks);}
            require(Math.abs(a.checksum-c.checksum)<0.05,"benchmark parity");
            oldTimes[i]=a.nanos;rustTimes[i]=c.nanos;oldBytes[i]=a.bytes;rustBytes[i]=c.bytes;
        }
        Arrays.sort(oldTimes);Arrays.sort(rustTimes);Arrays.sort(oldBytes);Arrays.sort(rustBytes);
        System.out.printf("Synthetic PCM %s %s %d Hz %dch 1200 blocks: managed %.3f ms %,d JVM bytes; Rust %.3f ms %,d JVM bytes%n",
            peaks?"waveform":"speech",floating?"float":"short",rate,channels,oldTimes[2]/1e6,oldBytes[2],rustTimes[2]/1e6,rustBytes[2]);
    }
    public static void main(String[] args){
        NativePcmProcessing engine=new NativePcmProcessing();engine.parity();
        engine.bench(false,48000,2,false);engine.bench(true,44100,2,false);
        engine.bench(false,8000,1,false);engine.bench(false,48000,2,true);engine.bench(true,48000,2,true);
    }
}

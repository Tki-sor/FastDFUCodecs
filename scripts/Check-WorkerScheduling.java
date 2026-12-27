import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local scheduler control. No Minecraft, DFU or mod code runs here. The harness
 * pins only this temporary JVM to one logical processor before releasing "go".
 */
final class CheckWorkerScheduling {
    static final int ITERATIONS=24_000_000;
    static final long BUSY_NS=500_000_000L;
    static volatile long sink;

    static long job(int iterations){
        long x=0x9e3779b97f4a7c15L;
        for(int i=0;i<iterations;i++){
            x^=x<<13;
            x^=x>>>7;
            x^=x<<17;
        }
        return x;
    }

    static final class Trial {
        final CountDownLatch ready=new CountDownLatch(2),go=new CountDownLatch(1);
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        volatile long release;
        long began,finished,otherStart,otherEnd,value;
        Thread thread(String name,int priority,Runnable action){
            return Thread.ofPlatform().name(name).priority(priority).daemon(true).unstarted(()->{
                try{
                    if(Thread.currentThread().getPriority()!=priority)throw new IllegalStateException("Wrong priority");
                    ready.countDown();
                    go.await();
                    action.run();
                }catch(Throwable e){failure.compareAndSet(null,e);}
            });
        }
        void run(int priority,boolean busy,long expected)throws Exception{
            var worker=thread("Measured worker",priority,()->{
                began=System.nanoTime();
                value=job(ITERATIONS);
                finished=System.nanoTime();
            });
            var peer=thread("Normal peer",Thread.NORM_PRIORITY,()->{
                otherStart=System.nanoTime();
                if(busy)while(System.nanoTime()-release<BUSY_NS)sink=job(20_000);
                otherEnd=System.nanoTime();
            });
            worker.start();
            peer.start();
            if(!ready.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Barrier unavailable");
            Thread.sleep(15);
            release=System.nanoTime();
            go.countDown();
            worker.join();
            peer.join();
            if(failure.get()!=null)throw new IllegalStateException(failure.get());
            if(value!=expected)throw new IllegalStateException("Work changed");
        }
        double ms(long t){return (t-release)*1e-6;}
    }
    public static void main(String[] args)throws Exception{
        long wait=System.nanoTime();
        while(!Files.exists(Path.of("go"))){
            if(System.nanoTime()-wait>60_000_000_000L)throw new IOException("Missing affinity handshake");
            Thread.sleep(20);
        }
        int blocks=Integer.parseInt(args[0]);
        if(blocks<4||blocks>40||blocks%4!=0)throw new IllegalArgumentException("Use complete four-block cycles");
        long expected=job(ITERATIONS);
        for(int i=0;i<6;i++)sink=job(ITERATIONS);
        for(int p:new int[]{1,5})new Trial().run(p,true,expected);
        int[][] order={{0,1,3,2},{1,2,0,3},{2,3,1,0},{3,0,2,1}};
        try(var out=Files.newBufferedWriter(Path.of("observations.csv"),StandardOpenOption.CREATE_NEW)){
            out.write("jdk,block,position,busy,priority,iterations,budget_ms,start_ms,completed_ms,peer_start_ms,peer_completed_ms\n");
            for(int i=0;i<blocks;i++){
                int pos=0;
                for(int test:order[i%4]){
                    boolean busy=test>=2;
                    int priority=test%2==0?Thread.MIN_PRIORITY:Thread.NORM_PRIORITY;
                    var run=new Trial();
                    run.run(priority,busy,expected);
                    out.write(String.format(Locale.ROOT,"%d,%d,%d,%s,%d,%d,%d,%.3f,%.3f,%.3f,%.3f%n",
                            Runtime.version().feature(),i+1,++pos,busy,priority,ITERATIONS,busy?BUSY_NS/1_000_000L:0L,
                            run.ms(run.began),run.ms(run.finished),run.ms(run.otherStart),run.ms(run.otherEnd)));
                }
            }
        }
    }
}

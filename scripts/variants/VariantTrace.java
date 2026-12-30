package dev.fastdfu;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Test JAR only. Group by the exact ordered axes of one builder. No names in the output. */
final class VariantTrace {
    private static final AtomicInteger ids=new AtomicInteger();
    private final Map<List<List<String>>,Integer> index=new HashMap<>();
    private final History history=new History();
    VariantTrace(){
        Runtime.getRuntime().addShutdownHook(new Thread(null,history,"variant-counts",0,false));
    }
    void start(List<List<String>> product,List<List<String>> axes){
        Integer key=index.get(axes);
        if(key==null){
            key=index.size();
            index.put(List.copyOf(axes),key);
            // Only immutable lists produced by the pinned builder and Guava are queried.
            int[] data=new int[product.size()+1];
            data[0]=axes.size();
            for(int i=0;i<product.size();i++){
                var row=product.get(i);
                int length=Math.max(0,row.size()-1);
                for(int j=0;j<row.size();j++)length+=row.get(j).length();
                data[i+1]=length;
            }
            history.lengths.add(data);
        }
        history.events.add(key);
    }
    void hit(boolean cached,int length){
        if(cached){history.hits++;history.hitChars+=length;}
        else {history.builds++;history.builtChars+=length;}
    }
    private static final class History implements Runnable {
        final int id=ids.incrementAndGet();
        final List<int[]> lengths=new ArrayList<>();
        final List<Integer> events=new ArrayList<>();
        long hits,hitChars,builds,builtChars;
        @Override public void run(){
            if(events.isEmpty())return;
            try(var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(
                    Path.of("variant-"+id+".bin"),StandardOpenOption.CREATE_NEW)))){
                out.writeInt(0x4d565431);
                out.writeInt(lengths.size());
                out.writeInt(events.size());
                out.writeLong(hits);out.writeLong(hitChars);
                out.writeLong(builds);out.writeLong(builtChars);
                for(var data:lengths){
                    out.writeInt(data.length-1);
                    for(int x:data)out.writeInt(x);
                }
                for(int x:events)out.writeInt(x);
                out.writeInt(0x4d565431);
            } catch(IOException ex){throw new UncheckedIOException(ex);}
        }
    }
}

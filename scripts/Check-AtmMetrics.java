package fastdfuprobe.atm;

import java.util.*;

/** Local test in a second VM with no Minecraft classes. Never packaged with the timer. */
final class CheckAtmMetrics {
    static volatile byte[] scratch;
    static Map<String,Long> sample(String phase){
        String row=AtmMetrics.capture(phase);
        if(!row.startsWith("metrics "+phase+" "))throw new AssertionError(row);
        Map<String,Long> data=new HashMap<>();
        for(String word:row.split(" ")){
            int split=word.indexOf('=');
            if(split>0 && data.put(word.substring(0,split),Long.parseLong(word.substring(split+1)))!=null)
                throw new AssertionError("Duplicate field");
        }
        return data;
    }
    public static void main(String[] args){
        var before=sample("open");
        // Exercise natural young collections with a 48 MiB test heap.
        for(int i=0;i<2048;i++)scratch=new byte[65536];
        var after=sample("ready");
        long delta=after.get("allocated")-before.get("allocated");
        if(delta<2048L*65536 || after.get("gc")<=before.get("gc") || after.get("cpuNs")<0 ||
                after.get("used")<=0 || after.get("nonheap")<=0 || after.get("lastGcHeap")<=0 ||
                after.get("lastGcAge")<0 || after.get("metaspace")<=0 ||
                after.get("lastGcHeap")>Runtime.getRuntime().maxMemory())throw new AssertionError(after);
        System.out.println("Java "+Runtime.version()+" natural GC and allocation metrics OK");
    }
}

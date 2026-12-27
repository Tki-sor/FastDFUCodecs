package fastdfuprobe.atm;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;

/** Event snapshots for the direct ATM10 comparison. No forced GC, sampling thread or external profiler. */
final class AtmMetrics {
    static String capture(String phase) {
        long at=System.currentTimeMillis();
        var mm=ManagementFactory.getMemoryMXBean();
        var heap=mm.getHeapMemoryUsage();
        var threads=ManagementFactory.getThreadMXBean();
        long bytes=-1;
        if(threads instanceof com.sun.management.ThreadMXBean t && t.isThreadAllocatedMemorySupported()
                && t.isThreadAllocatedMemoryEnabled())bytes=t.getTotalThreadAllocatedBytes();
        long cycles=0,ms=0;
        for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){
            cycles+=Math.max(0,gc.getCollectionCount());
            ms+=Math.max(0,gc.getCollectionTime());
        }
        var os=ManagementFactory.getOperatingSystemMXBean();
        long cpu=os instanceof com.sun.management.OperatingSystemMXBean p?p.getProcessCpuTime():-1;
        return "metrics "+phase+" epoch="+at+" used="+heap.getUsed()+" committed="+heap.getCommitted()
                +" nonheap="+mm.getNonHeapMemoryUsage().getUsed()+" allocated="+bytes+" gc="+cycles
                +" gcms="+ms+" cpuNs="+cpu+" classes="+ManagementFactory.getClassLoadingMXBean().getTotalLoadedClassCount()
                +poolUsage();
    }
    // Last actual collection, even if it was young-only. No artificial collection
    // or changes to references held by mods. Age makes stale observations visible.
    private static String poolUsage(){
        try {
            com.sun.management.GcInfo last=null;
            for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){
                if(gc instanceof com.sun.management.GarbageCollectorMXBean bean){
                    var info=bean.getLastGcInfo();
                    if(info!=null && (last==null || info.getEndTime()>last.getEndTime()))last=info;
                }
            }
            long at=ManagementFactory.getRuntimeMXBean().getUptime();
            long bytes=0,meta=0;
            boolean complete=last!=null;
            for(var pool:ManagementFactory.getMemoryPoolMXBeans()){
                String name=pool.getName();
                if(pool.getType()==MemoryType.HEAP && complete){
                    var usage=last.getMemoryUsageAfterGc().get(name);
                    if(usage==null)complete=false;
                    else bytes+=usage.getUsed();
                }
                if(name.equals("Metaspace")){
                    var usage=pool.getUsage();
                    if(usage!=null)meta+=usage.getUsed();
                }
            }
            return (complete && bytes>0?" lastGcHeap="+bytes+" lastGcAge="+Math.max(0,at-last.getEndTime()):"")
                    +(meta>0?" metaspace="+meta:"");
        }catch(RuntimeException | LinkageError unsupported){
            return "";
        }
    }
    static String recipeCheck(){
        try{return "inventory "+AtmRecipeCheck.verify();}
        catch(RuntimeException|LinkageError ex){
            var cause=ex;
            while(cause.getCause()!=null && cause.getCause()!=cause)cause=cause.getCause();
            ex.printStackTrace(System.err);
            return "inventory_error "+cause.getClass().getName();
        }
    }
}

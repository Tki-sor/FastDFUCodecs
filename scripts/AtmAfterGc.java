package fastdfuprobe.atm;

import com.sun.management.GcInfo;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.Map;

/**
 * Optional observer only, never a mod entry point. The observer invokes this
 * after the final timed event and after the model or JEI checks have returned.
 * A measured full G1 collection is a snapshot, not a minimum memory requirement.
 */
final class AtmAfterGc {
    private AtmAfterGc() {}
    private static final String UNAVAILABLE="retained complete=0";
    private static boolean option(String name) {
        return Boolean.parseBoolean(ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
                .getVMOption(name).getValue());
    }

    static String capture() {
        try {
            if(option("DisableExplicitGC")||option("ExplicitGCInvokesConcurrent"))return UNAVAILABLE;
            var vm=ManagementFactory.getRuntimeMXBean();
            var old=ManagementFactory.getGarbageCollectorMXBeans().stream()
                    .filter(gc->gc.getName().equals("G1 Old Generation"))
                    .filter(com.sun.management.GarbageCollectorMXBean.class::isInstance)
                    .map(com.sun.management.GarbageCollectorMXBean.class::cast).findFirst().orElse(null);
            if(old==null)return UNAVAILABLE;
            var pools=ManagementFactory.getMemoryPoolMXBeans();
            var classes=ManagementFactory.getClassLoadingMXBean();
            long before=old.getCollectionCount(),start=vm.getUptime();
            System.gc();
            long now=vm.getUptime();
            GcInfo info=old.getLastGcInfo();
            // HotSpot's GC timestamps and RuntimeMXBean uptime can use different
            // origins. Match an individual collection by counter and duration.
            if(info==null||before<0||old.getCollectionCount()!=before+1||info.getId()!=before+1||
                    now<start||info.getDuration()<0||info.getDuration()>now-start+2)return UNAVAILABLE;
            Map<String,MemoryUsage> usage=info.getMemoryUsageAfterGc();
            long heap=0,committed=0,meta=0,nonheap=0;
            for(var pool:pools){
                String name=pool.getName();
                var value=usage.get(name);
                if(value==null||value.getUsed()<0)return UNAVAILABLE;
                if(pool.getType()==MemoryType.HEAP){
                    heap+=value.getUsed();committed+=value.getCommitted();
                }else nonheap+=value.getUsed();
                if(name.equals("Metaspace"))meta=value.getUsed();
            }
            if(heap<=0||committed<heap||meta<=0||nonheap<meta)return UNAVAILABLE;
            return "retained complete=1 heap="+heap+" committed="+committed+" nonheap="+nonheap
                    +" metaspace="+meta+" classes="+classes.getLoadedClassCount()
                    +" pause="+info.getDuration()+" end="+now;
        }catch(RuntimeException|LinkageError unsupported){
            return UNAVAILABLE;
        }
    }
}

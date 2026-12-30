import com.sun.management.ThreadMXBean;
import dev.fastdfu.GridRuns;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

/** Compare cold union kernels on all records. The cache itself stays unopened by the mod. */
final class ReplayGridRuns {
    static final ThreadMXBean bean=(ThreadMXBean)ManagementFactory.getThreadMXBean();
    record Run(int eligible,long cells,long cpu,long elapsed,long allocated) {}

    static boolean fill(ReplayAtmVoxel.Case c) {
        var out=c.size();
        var a=c.a().size();
        var b=c.b().size();
        return GridRuns.addUnit(out.x(),out.y(),out.z(),c.map(),
                a.x(),a.y(),a.z(),c.a().bits(),b.x(),b.y(),b.z(),c.b().bits(),c.result(),c.bounds());
    }
    static Run replay(ReplayAtmVoxel.Case[] records,boolean runs) {
        for(var c:records)c.reset();
        int used=0;
        long cells=0;
        long startCPU=bean.getCurrentThreadCpuTime();
        long startBytes=bean.getCurrentThreadAllocatedBytes();
        long start=System.nanoTime();
        for(var c:records){
            if(runs && fill(c)){
                used++;
                cells+=c.size().volume();
            }else c.traverse();
        }
        long elapsed=System.nanoTime()-start;
        long bytes=bean.getCurrentThreadAllocatedBytes()-startBytes;
        long cpu=bean.getCurrentThreadCpuTime()-startCPU;
        for(int i=0;i<records.length;i++)records[i].verify(i,false);
        if(cpu<0 || bytes<0)throw new AssertionError("Missing thread metrics");
        return new Run(used,cells,cpu,elapsed,bytes);
    }
    public static void main(String[] args)throws Exception{
        int n=Integer.parseInt(args[0]);
        if(n<1||n>32)throw new IllegalArgumentException("Expected 1 to 32 pairs");
        if(!bean.isCurrentThreadCpuTimeSupported()||!bean.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Thread counters unavailable");
        if(!bean.isThreadCpuTimeEnabled())bean.setThreadCpuTimeEnabled(true);
        if(!bean.isThreadAllocatedMemoryEnabled())bean.setThreadAllocatedMemoryEnabled(true);
        var records=ReplayAtmVoxel.parse();
        replay(records,false);
        var control=replay(records,true);
        if(control.eligible==0)throw new AssertionError("No eligible union");
        try(var csv=Files.newBufferedWriter(Path.of("pairs.csv"),StandardOpenOption.CREATE_NEW)){
            csv.write("pair,order,mode,records,eligible,eligible_cells,cpu_ns,wall_ns,allocated_B\n");
            for(int k=0;k<n;k++){
                for(int i=0;i<2;i++){
                    boolean runs=((k+i)&1)!=0;
                    var r=replay(records,runs);
                    if(runs&&(r.eligible!=control.eligible||r.cells!=control.cells))
                        throw new AssertionError("Inconsistent eligibility");
                    csv.write(String.format(Locale.ROOT,"%d,%d,%s,%d,%d,%d,%d,%d,%d%n",
                            k+1,i+1,runs?"runs":"traverse",records.length,r.eligible,r.cells,r.cpu,r.elapsed,r.allocated));
                }
            }
        }
        System.out.printf(Locale.ROOT,"pairs=%d eligible=%d eligible_cells=%d comparisons_including_warmup=%d mismatches=0%n",
                n,control.eligible,control.cells,(2L*n+2)*records.length);
    }
}

package dev.fastdfu;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/** Read-only replay of numerical table coordinates in a separate JVM. */
public final class ArenaReplay {
    private static final int MAGIC=0x46415231;
    private static final com.sun.management.ThreadMXBean BEAN =
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static int readCount;
    private static long totalCapacity,totalMarks,totalMerges,totalNonzero,totalAlloc,cpu,queryCpu,checksum;
    private static long mixedCpu,mixedChecks,lookups;
    private static volatile long sink;
    private static final long[] EMPTY=new long[0];
    private static final int SHIFTS=8;
    private static final long[] pageTotals=new long[SHIFTS],wordTotals=new long[SHIFTS];

    private record Trace(int capacity,int items,int words,long time,int count,ByteBuffer data){}
    private record Table(long[] dense,RecipeArena arena){}
    private static void require(boolean ok,String kind) {
        if(!ok) throw new AssertionError(kind);
    }
    private static Trace load(Path file)throws IOException{
        long size=Files.size(file);
        require(size>=40&&size<=(512L<<20)&&(size-40)%5==0,"invalid trace length");
        byte[] encoded=Files.readAllBytes(file);
        require(encoded.length==size,"trace changed");
        var b=ByteBuffer.wrap(encoded);
        require(b.getInt()==MAGIC&&b.getInt(encoded.length-4)==MAGIC,"format");
        int length=b.getInt(),items=b.getInt(),words=b.getInt();
        long time=b.getLong();
        require(items>=0&&words>=64&&length>=(1<<17)&&length<=(1<<27)&&length==(long)Math.max(1,items)*words,"dimensions");
        int count=(int)((size-40)/5);
        require(b.getLong(encoded.length-16)==count,"count");
        CRC32C crc=new CRC32C();
        crc.update(encoded,0,encoded.length-8);
        require((int)crc.getValue()==b.getInt(encoded.length-8),"CRC");
        b.limit(encoded.length-16);
        var data=b.slice();
        for(int i=0;i<count;i++) {
            int index=data.getInt(),bit=data.get()&255;
            require(index>=0&&index<length&&bit<64,"coordinate");
        }
        return new Trace(length,items,words,time,count,data.rewind());
    }
    private static long counter(String text,String key){
        var m=Pattern.compile(" "+key+"=(\\d+)\\b").matcher(text);
        require(m.find(),"missing metric "+key);
        return Long.parseLong(m.group(1));
    }
    // Exercise the parser in a new work directory, without opening a game trace.
    private static void controls(Path work)throws IOException {
        Path file=work.resolve("fixture.far");
        var b=ByteBuffer.allocate(45);
        b.putInt(MAGIC).putInt(131072).putInt(2048).putInt(64).putLong(10);
        b.putInt(131071).put((byte)63).putLong(1).putInt(0).putInt(MAGIC);
        byte[] valid=b.array();
        seal(valid);
        Files.write(file,valid,StandardOpenOption.CREATE_NEW);
        var t=load(file);
        require(t.count==1&&t.data.getInt()==131071&&t.data.get()==63,"valid fixture");
        int failures=0;
        for(String test:List.of("short","extra","magic","end","crc","size","max","marks","index","bit")){
            var copy=ByteBuffer.wrap(valid.clone());
            switch(test){
                case "short" -> copy=ByteBuffer.wrap(Arrays.copyOf(valid,44));
                case "extra" -> copy=ByteBuffer.wrap(Arrays.copyOf(valid,46));
                case "magic" -> copy.putInt(0,0);
                case "end" -> copy.putInt(41,0);
                case "crc" -> copy.putInt(24,13);
                case "size" -> copy.putInt(8,2049);
                case "max" -> copy.putInt(4,1<<28).putInt(8,1<<22);
                case "marks" -> copy.putLong(29,2);
                case "index" -> copy.putInt(24,131072);
                case "bit" -> copy.put(28,(byte)64);
            }
            if(copy.capacity()==45&&!test.equals("crc"))seal(copy.array());
            Files.write(file,copy.array(),StandardOpenOption.TRUNCATE_EXISTING);
            try { load(file); }
            catch(AssertionError expected){failures++;continue;}
            throw new AssertionError("accepted malformed "+test);
        }
        System.out.println("trace parser controls=10 rejected="+failures);
    }
    private static void seal(byte[] array){
        CRC32C crc=new CRC32C();
        crc.update(array,0,array.length-8);
        ByteBuffer.wrap(array).putInt(array.length-8,(int)crc.getValue());
    }
    private static Table build(Trace t,boolean flat) {
        var a=flat?null:RecipeArena.create(t.capacity,t.items,t.words);
        require(flat||a!=null,"paged branch unavailable");
        long[] dst=flat?new long[t.capacity]:EMPTY;
        ByteBuffer data=t.data.rewind();
        if(flat){
            while(data.hasRemaining())dst[data.getInt()] |= 1L << data.get();
        }else{
            while(data.hasRemaining())RecipeArena.mark(a,dst,data.getInt(),1L << data.get());
        }
        return new Table(dst,a);
    }
    private static long query(Table table,Trace t) {
        long[] tmp=new long[t.words+2];
        long sum=0;
        for(int base=0;base<t.capacity;base+=t.words){
            if(table.arena==null){
                for(int i=0;i<t.words;i++)tmp[i]|=table.dense[base+i];
            }else require(RecipeArena.merge(table.arena,tmp,base,t.words)==t.words,"not a paged read");
            sum=sum*31+tmp[(base/t.words)%t.words];
        }
        return sum+Arrays.hashCode(tmp);
    }
    // Explicit synthetic locality test. A mark identifies a row with at
    // least one useful item, not an observed player interaction. Draw
    // three out of four inputs from those rows and one uniformly at random.
    private static int[] inputs(Trace t){
        var random=new SplittableRandom(0xfc19);
        var rows=new int[32768];
        for(int i=0;i<rows.length;i++){
            int row=(i&3)!=0 && t.count>0
                    ? t.data.getInt(5*random.nextInt(t.count))/t.words
                    : random.nextInt(Math.max(1,t.items));
            rows[i]=row*t.words;
        }
        return rows;
    }
    private static long mixed(Table table,Trace t,int[] rows){
        long[] tmp=new long[t.words];
        long sum=0;
        for(int i=0;i<rows.length;i++){
            if((i&3)==0)Arrays.fill(tmp,0L);
            int base=rows[i];
            if(table.arena==null){
                for(int j=0;j<t.words;j++)tmp[j]|=table.dense[base+j];
            }else require(RecipeArena.merge(table.arena,tmp,base,t.words)==t.words,"not a paged read");
            sum=31*sum+tmp[i%t.words];
        }
        return sum+Arrays.hashCode(tmp);
    }
    private static void warm(boolean flat){
        var b=ByteBuffer.allocate(5*65536);
        for(int i=0;i<65536;i++)b.putInt((i*47)&131071).put((byte)(i%64));
        var t=new Trace(131072,2048,64,0,65536,b.flip());
        int[] rows=inputs(t);
        for(int r=0;r<6;r++){
            Table table=build(t,flat);
            sink+=query(table,t)+mixed(table,t,rows);
        }
    }
    private static void verify(Trace t,Table actual) {
        Table oracle=build(t,true);
        var report=OfflineArenaRows.verify(oracle.dense,Math.max(1,t.items),t.words,
                (dst,base,words)->RecipeArena.merge(actual.arena,dst,base,words));
        totalMerges+=report.offlineMerges();
        totalNonzero+=report.nonzeroWords();
        int[] last = new int[SHIFTS];
        Arrays.fill(last,-1);
        for(int i=0;i<t.capacity;i++){
            if(oracle.dense[i]==0)continue;
            for(int shift=0;shift<SHIFTS;shift++){
                int at=i>>>shift;
                if(last[shift]!=at){
                    last[shift]=at;
                    pageTotals[shift]++;
                    wordTotals[shift]+=Math.min(1<<shift,t.capacity-(at<<shift));
                }
            }
        }
    }
    private static void replay(Path file,boolean flat,boolean full,PrintWriter out)throws IOException{
        Trace t=load(file);
        long before=BEAN.getCurrentThreadAllocatedBytes();
        long t0=BEAN.getCurrentThreadCpuTime();
        Table table=build(t,flat);
        long t1=BEAN.getCurrentThreadCpuTime();
        long allocated=BEAN.getCurrentThreadAllocatedBytes()-before;
        long hash=query(table,t);
        long t2=BEAN.getCurrentThreadCpuTime();
        int[] rows=inputs(t);
        long t3=BEAN.getCurrentThreadCpuTime();
        long mixedHash=mixed(table,t,rows);
        mixedCpu+=BEAN.getCurrentThreadCpuTime()-t3;
        mixedChecks=mixedChecks*31+mixedHash;
        lookups+=rows.length;
        if(full)verify(t,table);
        checksum=checksum*31+hash;
        totalAlloc+=allocated;
        cpu+=t1-t0;
        queryCpu+=t2-t1;
        totalCapacity+=t.capacity;
        totalMarks+=t.count;
        out.printf(Locale.ROOT,"%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",++readCount,t.time,
                t.capacity,t.items,t.words,t.count,allocated,t1-t0,t2-t1,hash);
    }
    public static void main(String[] args)throws Exception{
        if(args.length==2&&args[0].equals("controls")){controls(Path.of(args[1]));return;}
        if(args.length!=3||!Set.of("dense","paged","verify").contains(args[0]))
            throw new IllegalArgumentException("dense|paged|verify game-directory new-csv");
        boolean flat=args[0].equals("dense"),full=args[0].equals("verify");
        require(!Options.DIAGNOSTICS&&!Options.VERIFY_RECIPE_ARENA,"use normal options for offline replay");
        Path root=Path.of(args[1]);
        List<Path> files;
        try(var stream=Files.list(root)){
            files=stream.filter(p->p.getFileName().toString().matches("arena-[0-9]{4}[.]far"))
                .sorted().toList();
        }
        String stats=Files.readAllLines(root.resolve("trials/1/probe.txt")).stream()
                .filter(l->l.contains(" stats [fastdfucodecs] ")).reduce((a,b)->b).orElseThrow();
        require(files.size()>0&&counter(stats,"RECIPE_TABLES")==files.size(),"incomplete tables");
        for(int i=0;i<files.size();i++){
            var f=files.get(i);
            require(Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS)
                    &&f.getFileName().toString().equals(String.format(Locale.ROOT,"arena-%04d.far",i+1)),"trace sequence");
        }
        require(counter(stats,"RECIPE_MISMATCH")==0,"failed game shadow check");
        require(BEAN.isThreadAllocatedMemoryEnabled() && BEAN.isCurrentThreadCpuTimeSupported(),"no thread metrics");
        warm(flat);
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[2]),StandardOpenOption.CREATE_NEW))){
            out.println("table,created_ms,length,items,words,marks,allocation_B,build_cpu_ns,read_cpu_ns,checksum");
            for(var file:files)replay(file,flat,full,out);
            if(out.checkError())throw new IOException("output");
        }
        require(counter(stats,"RECIPE_MARK_CHECK")==totalMarks&&counter(stats,"RECIPE_DENSE_WORDS")==totalCapacity,
                "incomplete marks or capacity");
        if(full){
            require(pageTotals[0]==totalNonzero,"coverage");
            for(int s=0;s<SHIFTS;s++)System.out.printf(Locale.ROOT,"page_words=%d pages=%d occupied_words=%d%n",
                    1<<s,pageTotals[s],wordTotals[s]);
        }
        System.out.printf(Locale.ROOT,"mode=%s tables=%d capacity=%d marks=%d nonzero=%d offline_merges=%d allocation_B=%d build_cpu_ns=%d read_cpu_ns=%d mixed_reads=%d mixed_cpu_ns=%d mixed_hash=%d checksum=%d mismatches=0%n",
                args[0],readCount,totalCapacity,totalMarks,totalNonzero,totalMerges,totalAlloc,cpu,queryCpu,lookups,mixedCpu,mixedChecks,checksum);
    }
}

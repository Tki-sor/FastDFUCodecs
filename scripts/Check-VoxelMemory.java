import com.sun.management.ThreadMXBean;
import dev.fastdfu.VoxelCache;
import java.io.*;
import java.lang.management.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Standalone JDK 21+ fixture, no game classes. Use a disposable cwd, the mod JAR,
 * and Check-VoxelMemory.ps1. Read cost includes class initialization. Retained
 * heap is a difference of forced-GC heap readings in a serial-GC test JVM only.
 */
class CheckVoxelMemory {
    private static final ThreadMXBean THREAD=(ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final MemoryMXBean MEMORY=ManagementFactory.getMemoryMXBean();
    private static final int FORMAT=Integer.getInteger("fixture.format",1);
    private static final Path IMAGE=Path.of("config","fastdfucodecs","voxel-v"+FORMAT+".bin");
    private static final int HEADER=16, CAP=64<<20, MAGIC=0x46445658, COMPRESSED=0x4644565a;
    private static final int[] BOUNDS={0,0,0,15,7,7};
    private static long heap() {
        System.gc();
        System.gc();
        return MEMORY.getHeapMemoryUsage().getUsed();
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError("Voxel cache check failed"); }
    private static long counter(String report,String field) {
        for (String token:report.split(" ")) if(token.startsWith(field+"="))
            return Long.parseLong(token.substring(field.length()+1));
        throw new AssertionError(field);
    }
    private static BitSet readBits(ByteBuffer in,int cells) {
        int n=in.getInt();
        check(cells>0 && cells<=(1<<20) && n>=0 && n<=(cells+63)/64 && n*8<=in.remaining());
        long[] data=new long[n];
        for(int i=0;i<n;i++) data[i]=in.getLong();
        var bits=BitSet.valueOf(data);
        check(bits.length()<=cells && (n==0||data[n-1]!=0));
        return bits;
    }
    private record Record(int x,int y,int z,int[] map,
                          int ax,int ay,int az,BitSet a,int bx,int by,int bz,BitSet b,
                          BitSet result,int[] bounds,BitSet target,int[] out) {
        VoxelCache.Query query(){
            return VoxelCache.query(x,y,z,map,ax,ay,az,a,bx,by,bz,b,target);
        }
        void verify() {
            target.clear();
            Arrays.fill(out,-42);
            check(query().restore(target,out));
            check(result.equals(target) && Arrays.equals(bounds,out));
        }
        void restore() {
            target.clear();
            check(query().restore(target,out));
        }
    }
    private static int volume(int x,int y,int z) {
        check(x>=1 && y>=1 && z>=1 && x<=512 && y<=512 && z<=512);
        int v=x*y*z;check(v<=(1<<20));return v;
    }
    // Read the trusted test image independently and prepare the same set of calls
    // for both versions. Preparing inputs is outside the measurement.
    private static Record[] parse(Path file)throws IOException{
        long length=Files.size(file);check(length>=HEADER && length<=CAP);
        byte[] plain;
        try(var stream=Files.newInputStream(file);var input=new DataInputStream(stream)){
            if(input.readInt()==COMPRESSED){
                int size=input.readInt();check(size>=HEADER && size<=CAP);
                try(var inflater=new InflaterInputStream(input)){
                    plain=inflater.readNBytes(size);
                    check(plain.length==size && inflater.read()==-1);
                }
            }else plain=Files.readAllBytes(file);
        }
        var in=ByteBuffer.wrap(plain);
        check(in.getInt()==MAGIC);
        int version=in.getInt();
        check(version==1 || version==2);
        int count=in.getInt(),sum=in.getInt();check(count>0 && count<=32768);
        var crc=new CRC32C();crc.update(in.slice());check(sum==(int)crc.getValue());
        var cases=new Record[count];
        long totalCells=0;
        for(int i=0;i<count;i++){
            int x=in.getInt(),y=in.getInt(),z=in.getInt();
            int ax=in.getInt(),ay=in.getInt(),az=in.getInt();
            int bx=in.getInt(),by=in.getInt(),bz=in.getInt();
            int cells=volume(x,y,z);
            totalCells+=cells;check(totalCells<=1L<<30 && cells>=1024);
            int[] map=new int[2*(x+y+z)];for(int k=0;k<map.length;k++)map[k]=in.getInt();
            var a=readBits(in,volume(ax,ay,az));var b=readBits(in,volume(bx,by,bz));
            var stored=readBits(in,cells);
            int[] bounds=new int[6];for(int k=0;k<6;k++)bounds[k]=in.getInt();
            cases[i]=new Record(x,y,z,map,ax,ay,az,a,bx,by,bz,b,stored,bounds,new BitSet(cells),new int[6]);
        }
        check(!in.hasRemaining());return cases;
    }
    private static void measure(Path file,boolean disk)throws Exception{
        check(THREAD.isThreadAllocatedMemoryEnabled()&&THREAD.isThreadCpuTimeEnabled()&&THREAD.isCurrentThreadCpuTimeSupported());
        Record[] cases=parse(file);
        check(Files.exists(IMAGE)==disk);
        Class.forName("dev.fastdfu.Options");
        Class.forName("dev.fastdfu.Stats");
        MEMORY.getHeapMemoryUsage();THREAD.getCurrentThreadAllocatedBytes();THREAD.getCurrentThreadCpuTime();heap();
        if(!disk)check(counter(VoxelCache.report(),"loaded")==0);
        long before=heap();
        long mem=THREAD.getCurrentThreadAllocatedBytes(),cpu=THREAD.getCurrentThreadCpuTime(),start=System.nanoTime();
        if(!disk)for(var row:cases){
            var query=row.query();
            check(!query.restore(row.target,row.out));
            query.store(row.result,row.bounds);
        }
        String summary=VoxelCache.report();
        long elapsed=System.nanoTime()-start,used=THREAD.getCurrentThreadCpuTime()-cpu,allocated=THREAD.getCurrentThreadAllocatedBytes()-mem;
        long kept=heap()-before;
        check(counter(summary,disk ? "loaded":"stored")==cases.length);
        for(var row:cases)row.verify();
        // Confirm reuse while measuring the hit path with identical preallocated results.
        int passes=5;
        long t=System.nanoTime();
        for(int i=0;i<passes;i++)for(var row:cases)row.restore();
        long lookup=System.nanoTime()-t;
        for(var row:cases)row.verify();
        long hits=counter(VoxelCache.report(),disk ? "disk":"memory");
        check(hits==(passes+2L)*cases.length);
        System.out.printf(Locale.ROOT,"mode=%s entries=%d bytes=%d read_us=%d wall_us=%d cpu_us=%d allocated_B=%d retained_B=%d hit_pass_us=%d hits=%d mismatches=0%n",
                disk?"read":"store",cases.length,counter(summary,"bytes"),counter(summary,"readUs"),elapsed/1000,used/1000,allocated,kept,
                lookup/(1000L*passes),hits);
    }
    private static VoxelCache.Query query(int[] map,BitSet a,BitSet b){
        return VoxelCache.query(16,8,8,map,16,8,8,a,16,8,8,b,new BitSet());
    }
    private static void edge(boolean warm){
        int[] values={-1,0,-128,127,-129,128,255,511,Integer.MIN_VALUE,Integer.MAX_VALUE};
        int count=0;
        for(int k:values)for(int pos:new int[]{1,33}){
            BitSet a=new BitSet(),b=new BitSet();
            a.set(pos);a.set(0);b.set(1023);
            var result=new BitSet();result.or(a);result.or(b);
            BitSet expected=(BitSet)result.clone();
            int[] bounds=BOUNDS.clone();
            int[] map=new int[64];map[63]=k;
            var q=query(map,a,b);
            if(!warm){
                check(!q.restore(new BitSet(),new int[6]));
                q.store(result,bounds);
            }
            var next=query(map.clone(),(BitSet)a.clone(),(BitSet)b.clone());
            a.flip(0);b.clear();result.clear();map[63]^=1;bounds[0]=1;
            var actual=new BitSet();var limits=new int[6];
            check(next.restore(actual,limits) && expected.equals(actual) && Arrays.equals(BOUNDS,limits));
            actual.clear();limits[0]=2;
            check(next.restore(actual,limits) && expected.equals(actual) && Arrays.equals(BOUNDS,limits));
            count++;
        }
        check(counter(VoxelCache.report(),warm?"loaded":"stored")==count);
        System.out.printf("edge_warm=%s entries=%d mismatches=0%n",warm,count);
    }
    private static void fixChecksum(byte[] image) {
        CRC32C crc=new CRC32C();
        crc.update(image,HEADER,image.length-HEADER);
        ByteBuffer.wrap(image).putInt(12,(int)crc.getValue());
    }
    private static byte[] zip(byte[] raw,int claimedLength) throws IOException {
        var data=new ByteArrayOutputStream();
        var out=new DataOutputStream(data);
        out.writeInt(COMPRESSED);out.writeInt(claimedLength);
        try(var stream=new DeflaterOutputStream(out)){stream.write(raw);}
        return data.toByteArray();
    }
    private static void bad(Path source,String mode)throws IOException{
        check(Files.size(source)<=65536);
        byte[] image=Files.readAllBytes(source);
        byte[] raw;
        if(ByteBuffer.wrap(image).getInt()==COMPRESSED){
            try(var in=new InflaterInputStream(new ByteArrayInputStream(image,8,image.length-8))){
                raw=in.readNBytes(65536);
                check(in.read()==-1);
            }
        }else raw=image;
        check(raw.length>HEADER+48 && ByteBuffer.wrap(raw).getInt()==MAGIC);
        byte[] damaged=switch(mode){
            case "checksum" -> {raw[12]^=1;yield raw;}
            case "foreign_header" -> {
                check(ByteBuffer.wrap(raw).getInt(4)==FORMAT);
                ByteBuffer.wrap(raw).putInt(4,3-FORMAT);
                yield raw;
            }
            case "raw_suffix" -> {
                byte[] extended=Arrays.copyOf(raw,raw.length+4);
                fixChecksum(extended);
                yield extended;
            }
            case "raw_duplicate" -> {
                byte[] twice=Arrays.copyOf(raw,raw.length*2-HEADER);
                System.arraycopy(raw,HEADER,twice,raw.length,raw.length-HEADER);
                var view=ByteBuffer.wrap(twice);
                view.putInt(8,2*view.getInt(8));
                fixChecksum(twice);
                yield twice;
            }
            case "zip_suffix" -> {
                byte[] bytes=zip(raw,raw.length);
                yield Arrays.copyOf(bytes,bytes.length+1);
            }
            case "zip_extra_output" -> zip(Arrays.copyOf(raw,raw.length+1),raw.length);
            case "zip_short_output" -> zip(raw,raw.length+1);
            case "zip_cap" -> zip(raw,CAP+1);
            case "zip_trailer" -> {
                byte[] bytes=zip(raw,raw.length);
                yield Arrays.copyOf(bytes,bytes.length-1);
            }
            default -> throw new IllegalArgumentException(mode);
        };
        Files.createDirectories(IMAGE.getParent());
        Files.write(IMAGE,damaged,StandardOpenOption.CREATE_NEW);
        String report=VoxelCache.report();
        check(counter(report,"loaded")==0 && counter(report,"bytes")==HEADER);
        edge(false); // No partial results, the former entries must all miss.
        System.out.println("rejected="+mode+" stale=0");
    }
    // Equal grids, identity mappings. Only the first operand has occupied cells.
    // The two extreme corners bound every result; the low bits make a unique key.
    private static void budgetKey(boolean wide,int id,boolean hit){
        int x=wide?128:16,y=wide?128:8,z=wide?64:8;
        int[] map=new int[2*(x+y+z)];
        int k=0;
        for(int size:new int[]{x,y,z})for(int i=0;i<size;i++){map[k++]=i;map[k++]=i;}
        BitSet a=BitSet.valueOf(new long[]{1L|((long)id<<1)}),b=new BitSet();
        a.set(x*y*z-1);
        int[] bounds={0,0,0,x-1,y-1,z-1},actual=new int[6];
        BitSet dest=new BitSet();
        var q=VoxelCache.query(x,y,z,map,x,y,z,a,x,y,z,b,dest);
        check(q!=null && q.restore(dest,actual)==hit);
        if(hit)check(a.equals(dest) && Arrays.equals(bounds,actual));
        else q.store(a,bounds);
    }
    private static void budget(String limit,String stage)throws Exception{
        boolean wide=limit.equals("bytes");
        int count=wide?253:32768;
        String start=VoxelCache.report();
        check(counter(start,"loaded")==switch(stage){case "fill" -> 0;case "refill" -> 1;default -> count;});
        long allocated=-1;
        switch(stage){
            case "fill" -> {
                for(int id=0;id<=count;id++)budgetKey(wide,id,false);
                check(counter(VoxelCache.report(),"stored")==count);
                if(wide)check(CAP-counter(VoxelCache.report(),"bytes")==120520);
            }
            case "keep" -> {
                for(int id=0;id<count;id++)budgetKey(wide,id,true);
                budgetKey(wide,count,false);
                check(counter(VoxelCache.report(),"stored")==0);
                var method=VoxelCache.class.getDeclaredMethod("snapshot");
                method.setAccessible(true);
                long before=THREAD.getCurrentThreadAllocatedBytes();
                check(method.invoke(null)==null);
                allocated=THREAD.getCurrentThreadAllocatedBytes()-before;
                check(before>=0 && allocated>=0 && allocated<(1<<20));
            }
            case "evict" -> {
                budgetKey(wide,7,true);
                budgetKey(wide,count,false);
                check(counter(VoxelCache.report(),"stored")==0);
            }
            case "refill" -> {
                budgetKey(wide,7,true);
                budgetKey(wide,count,false);
                budgetKey(wide,count,true);
                check(counter(VoxelCache.report(),"stored")==1);
            }
            default -> throw new IllegalArgumentException(stage);
        }
        String end=VoxelCache.report();
        System.out.printf("limit=%s stage=%s loaded=%d stored=%d bytes=%d%s mismatches=0%n",
                limit,stage,counter(end,"loaded"),counter(end,"stored"),counter(end,"bytes"),
                allocated<0?"":" snapshot_allocated_B="+allocated);
    }
    private static void lateInitialization(){
        // First use during VM shutdown. Registration of a second hook must fail.
        Runtime.getRuntime().addShutdownHook(new Thread(()->{
            String report=VoxelCache.report();
            check(counter(report,"loaded")==0 && counter(report,"bytes")==HEADER);
            check(query(new int[64],new BitSet(),new BitSet())==null);
            System.out.println("late_initialization disabled=true stale=0");
        }));
    }
    public static void main(String[] args)throws Exception{
        check(Files.readString(Path.of(".fastdfu-voxel-fixture")).trim().equals("isolated voxel benchmark"));
        switch(args[0]){
            case "read","store" -> measure(Path.of(args[1]),args[0].equals("read"));
            case "edge" -> edge(Files.exists(IMAGE));
            case "reject" -> bad(Path.of(args[1]),args[2]);
            case "budget" -> budget(args[1],args[2]);
            case "late" -> lateInitialization();
            default -> throw new IllegalArgumentException("read/store/edge/reject/budget/late");
        }
    }
}

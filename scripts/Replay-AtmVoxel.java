import com.sun.management.ThreadMXBean;
import dev.fastdfu.VoxelCache;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32C;
import java.util.zip.Inflater;

/**
 * Offline replay of an FDVX v1 or v2 image, optionally wrapped in FDVZ. Run via Replay-AtmVoxel.ps1.
 * Compares the post-mapping loop from 0.1.3 with the actual cache hit path in the supplied JAR.
 * One pass uses every saved key once. It cannot reconstruct the game's call order or frequency.
 * Disk load, shape construction, coordinate merging, result allocation, reset and validation
 * are not in the measured region. No Minecraft classes or user world are required.
 */
class ReplayAtmVoxel {
    private static final int FORMAT = Integer.getInteger("replay.format", 1);
    private static final Path IMAGE = Path.of("config", "fastdfucodecs", "voxel-v" + FORMAT + ".bin");
    private static final int MAX_BYTES = 64 << 20;
    private static final long MAX_CELLS = 1L << 30; // Bound the reusable target bitmaps to 128 MiB + rounding.
    private static final ThreadMXBean BEAN = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final int[] EMPTY = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                                        Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
    private static long cells, verified, hits;

    private static void require(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }

    record Size(int x, int y, int z) {
        int volume() { return x * y * z; }
        int index(int i, int j, int k) { return (i * y + j) * z + k; }

        static Size read(ByteBuffer in) throws IOException {
            var size = new Size(in.getInt(), in.getInt(), in.getInt());
            require(size.x >= 1 && size.x <= 512 && size.y >= 1 && size.y <= 512
                    && size.z >= 1 && size.z <= 512 && size.volume() <= (1 << 20), "Bad dimensions");
            return size;
        }
    }

    record Input(Size size, BitSet bits) {
        // Same bounds checks and storage index as isFullWide() on the exact BitSet shape.
        boolean full(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0) return false;
            return x < size.x && y < size.y && z < size.z && bits.get(size.index(x,y,z));
        }
    }

    private static BitSet bits(ByteBuffer in, Size size) throws IOException {
        int count = in.getInt();
        require(count >= 0 && count <= (size.volume()+63)/64 && count*8 <= in.remaining(), "Bad word count");
        long[] words = new long[count];
        for (int i=0; i<count; i++) words[i] = in.getLong();
        BitSet result = BitSet.valueOf(words);
        require((count == 0 || words[count-1] != 0) && result.length() <= size.volume(), "Bad grid data");
        return result;
    }

    private static ByteBuffer readImage() throws Exception {
        long n = Files.size(IMAGE);
        require(n >= 16 && n <= MAX_BYTES, "Bad image length");
        byte[] data = Files.readAllBytes(IMAGE);
        ByteBuffer raw = ByteBuffer.wrap(data);
        if (raw.getInt(0) != 0x4644565a) return raw;
        int length = raw.getInt(4);
        require(n <= (16 << 20) && length >= 16 && length <= MAX_BYTES, "Bad FDVZ length");
        var zip = new Inflater();
        try {
            zip.setInput(data, 8, data.length-8);
            byte[] plain = new byte[length];
            int pos = 0;
            while (pos < length) {
                int written = zip.inflate(plain, pos, length-pos);
                require(written != 0, "Incomplete FDVZ image");
                pos += written;
            }
            require(zip.finished() && zip.getRemaining() == 0, "Trailing FDVZ data");
            return ByteBuffer.wrap(plain);
        } finally { zip.end(); }
    }

    static Case[] parse() throws Exception {
        ByteBuffer in = readImage();
        require((FORMAT==1 || FORMAT==2) && in.getInt() == 0x46445658 && in.getInt() == FORMAT, "Bad FDVX header");
        int count = in.getInt(), expected = in.getInt();
        require(count >= 1 && count <= 32_768, "Empty or invalid cache");
        var crc = new CRC32C();
        crc.update(in.slice());
        require((int)crc.getValue() == expected, "Bad CRC32C");
        Case[] cases = new Case[count];
        for (int i=0; i<count; i++) {
            Size out = Size.read(in), a = Size.read(in), b = Size.read(in);
            cells += out.volume();
            require(cells <= MAX_CELLS && out.x*out.y >= 4 && out.volume() >= VoxelCache.MIN_CELLS,
                    "Ineligible grid or replay memory limit exceeded");
            int[] map = new int[2*(out.x + out.y + out.z)];
            for (int j=0; j<map.length; j++) map[j] = in.getInt();
            var left = new Input(a, bits(in,a));
            var right = new Input(b, bits(in,b));
            var stored = bits(in,out);
            int[] bounds = new int[6];
            for (int j=0; j<6; j++) bounds[j] = in.getInt();
            cases[i] = new Case(out, left, right, map, stored, bounds, new BitSet(out.volume()), new int[6]);
        }
        require(!in.hasRemaining(), "Trailing FDVX data");
        System.out.printf("records=%d cells=%d expanded_bytes=%d crc32c=ok%n", count,cells,in.limit());
        return cases;
    }

    record Case(Size size, Input a, Input b, int[] map, BitSet expected, int[] limits,
                        BitSet result, int[] bounds) {
        void reset() {
            result.clear();
            System.arraycopy(EMPTY,0,bounds,0,6);
        }

        void verify(int index, boolean cached) {
            if (!expected.equals(result) || !Arrays.equals(limits, bounds))
                throw new AssertionError("Grid or bounds mismatch in record " + index + " cache=" + cached);
        }

        void restore() {
            var query = VoxelCache.query(size.x, size.y, size.z, map,
                    a.size.x, a.size.y, a.size.z, a.bits, b.size.x, b.size.y, b.size.z, b.bits, result);
            if (query == null || !query.restore(result, bounds)) throw new AssertionError("Missing cached key");
        }

        // 0.1.3 fastdfu$join after the three IndexMerger callbacks finish. Preserve both
        // reads, grouped storage.set operations and the original inclusive maximum coordinates.
        void traverse() {
            int nx=size.x, ny=size.y, nz=size.z;
            int baseZ=(nx+ny)*2;
            for (int x=0; x<nx; x++) {
                int ax=map[2*x], bx=map[2*x+1];
                for (int y=0; y<ny; y++) {
                    int py=(nx+y)*2;
                    int ay=map[py], by=map[py+1];
                    int first=-1, last=-1, start=-1;
                    for (int z=0; z<nz; z++) {
                        int pz=baseZ+2*z;
                        boolean full=a.full(ax,ay,map[pz]) | b.full(bx,by,map[pz+1]);
                        if (full) {
                            if (first < 0) first=z;
                            if (start < 0) start=z;
                            last=z;
                        } else if (start >= 0) {
                            result.set(size.index(x,y,start), size.index(x,y,z));
                            start=-1;
                        }
                    }
                    if (first < 0) continue;
                    if (start >= 0) result.set(size.index(x,y,start), size.index(x,y,nz));
                    bounds[0]=Math.min(bounds[0],x);
                    bounds[1]=Math.min(bounds[1],y);
                    bounds[2]=Math.min(bounds[2],first);
                    bounds[3]=Math.max(bounds[3],x);
                    bounds[4]=Math.max(bounds[4],y);
                    bounds[5]=Math.max(bounds[5],last);
                }
            }
        }
    }

    private record Measurement(int passes, long cpu, long wall, long bytes) {
        double cpuMs() { return cpu / (passes * 1e6); }
        double wallMs() { return wall / (passes * 1e6); }
        double alloc() { return (double)bytes / passes; }
    }

    private static Measurement measure(Case[] cases, boolean cached, boolean warmup) {
        int passes=0;
        long cpu=0, wall=0, bytes=0, start=System.nanoTime();
        do {
            for (var item : cases) item.reset();
            long cpu0=BEAN.getCurrentThreadCpuTime();
            long alloc0=BEAN.getCurrentThreadAllocatedBytes();
            long t0=System.nanoTime();
            if (cached) {
                for (var item : cases) item.restore();
            } else {
                for (var item : cases) item.traverse();
            }
            wall += System.nanoTime()-t0;
            bytes += BEAN.getCurrentThreadAllocatedBytes()-alloc0;
            cpu += BEAN.getCurrentThreadCpuTime()-cpu0;
            for (int i=0; i<cases.length; i++) cases[i].verify(i,cached);
            if (cached) hits+=cases.length;
            verified+=cases.length;
            passes++;
            // Windows CPU time has coarse ticks. Repeat short kernels, report per full pass.
        } while (!warmup && cpu < 160_000_000L && passes < 32 && System.nanoTime()-start < 1_000_000_000L);
        return new Measurement(passes,cpu,wall,bytes);
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        int requested=args.length==0?0:Integer.parseInt(args[0]);
        if(args.length>1||requested<0||requested>32)throw new IllegalArgumentException("Expected 0 to 32 pairs");
        if (!BEAN.isCurrentThreadCpuTimeSupported() || !BEAN.isThreadAllocatedMemorySupported())
            throw new UnsupportedOperationException("Thread CPU time and allocation measurements required");
        if (!BEAN.isThreadCpuTimeEnabled()) BEAN.setThreadCpuTimeEnabled(true);
        if (!BEAN.isThreadAllocatedMemoryEnabled()) BEAN.setThreadAllocatedMemoryEnabled(true);
        long start=System.nanoTime();
        String loaded=VoxelCache.report();
        long elapsed=System.nanoTime()-start;
        System.out.printf("cache_init_ms=%.3f %s%n",elapsed/1e6,loaded);
        Case[] cases=parse();
        require(loaded.startsWith("loaded="+cases.length+" "), "Unexpected mod load count");
        measure(cases,false,true);
        measure(cases,true,true);
        int pairs=0;
        double[] cpu=new double[2], wall=new double[2], allocated=new double[2];
        try (var csv = Files.newBufferedWriter(Path.of("pairs.csv"), StandardOpenOption.CREATE_NEW)) {
            csv.write("pair,order,mode,passes,entries_per_pass,cells_per_pass,cpu_ns,wall_ns,allocated_B,cpu_ms_per_pass,wall_ms_per_pass,allocated_B_per_pass\n");
            for (int pair=0; pair<(requested==0?4:requested); pair++) {
                long begin=System.nanoTime();
                for (int order=0; order<2; order++) {
                    int kernel=(pair+order)&1;
                    String mode=kernel==0 ? "traverse_013" : "restore_014";
                    var sample=measure(cases,kernel==1,false);
                    cpu[kernel]+=sample.cpuMs();
                    wall[kernel]+=sample.wallMs();
                    allocated[kernel]+=sample.alloc();
                    csv.write(String.format("%d,%d,%s,%d,%d,%d,%d,%d,%d,%.6f,%.6f,%.2f%n",
                            pair+1,order+1,mode,sample.passes,cases.length,cells,sample.cpu,sample.wall,sample.bytes,
                            sample.cpuMs(),sample.wallMs(),sample.alloc()));
                }
                pairs++;
                long now=System.nanoTime();
                // Only the historical quick check has a time budget. When a
                // sample count is requested, never stop based on observed speed.
                if (requested==0 && now-start + 2*(now-begin) > 32_000_000_000L) break;
            }
        }
        String report=VoxelCache.report();
        require(report.contains(" disk="+hits+" ") && report.contains(" misses=0 "), "Unexpected hit totals");
        System.out.println("cache_end "+report);
        System.out.printf("pairs=%d warmup_passes_per_mode=1 comparisons_including_warmup=%d mismatches=0%n",
                pairs,verified);
        System.out.printf("mean_per_pass cpu_ms_013=%.3f cpu_ms_014=%.3f wall_ms_013=%.3f wall_ms_014=%.3f allocated_B_013=%.1f allocated_B_014=%.1f%n",
                cpu[0]/pairs,cpu[1]/pairs,wall[0]/pairs,wall[1]/pairs,allocated[0]/pairs,allocated[1]/pairs);
    }
}

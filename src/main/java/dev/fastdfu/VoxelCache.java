package dev.fastdfu;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Memoizes only the checked 1.21.1 bit-grid OR traversal. Coordinates are still merged
 * by the game. No game objects, class names, world identifiers or registry data on disk.
 */
public final class VoxelCache {
    public static final int MIN_CELLS = 1024;
    private static final int MAX_CELLS = 1 << 20;
    private static final int MAX_ENTRIES = 32_768;
    private static final int MAX_BYTES = 64 << 20;
    private static final int MAGIC = 0x46445658; // FDVX
    private static final int COMPRESSED = 0x4644565a; // FDVZ
    // v1 could have been populated with a third-party isFullWide implementation.
    // Leave it intact for downgrades. Do not import results based on CRC alone.
    private static final int VERSION = 2;
    private static final int HEADER = 16;
    private static final ConcurrentHashMap<Query, Value> entries = new ConcurrentHashMap<>();
    // Only accessed during class initialization or inside synchronized (entries).
    private static BitSet[] copies;
    private static final LongAdder disk = new LongAdder(), memory = new LongAdder(), missed = new LongAdder();
    private static final LongAdder diskCells = new LongAdder(), memoryCells = new LongAdder();
    private static volatile int usedBytes = HEADER;
    private static volatile boolean capacityMiss;
    private static int loaded, stored;
    private static long readNanos;
    private static final Path file = initialize();

    private VoxelCache() {}

    private static boolean full(int size) {
        if (size <= MAX_BYTES - usedBytes && entries.size() < MAX_ENTRIES) return false;
        // A record can be larger than the remaining space even when many KiB
        // are still free. Remember the actual rejection for the shutdown pass.
        if (!capacityMiss) capacityMiss = true;
        return true;
    }

    private static int volume(int x, int y, int z) {
        if (x < 1 || x > 512 || y < 1 || y > 512 || z < 1 || z > 512) return 0;
        int cells = x * y * z;
        return cells <= MAX_CELLS ? cells : 0;
    }

    private static boolean plain(BitSet bits, int volume) {
        return volume > 0 && bits != null && bits.getClass() == BitSet.class && bits.length() <= volume;
    }

    public static Query query(int x, int y, int z, int[] map, int ax, int ay, int az, BitSet a,
                              int bx, int by, int bz, BitSet b, BitSet target) {
        if (file == null || volume(x, y, z) < MIN_CELLS || map == null || map.length != 2 * (x+y+z)
                || !plain(a, volume(ax, ay, az))
                || !plain(b, volume(bx, by, bz)) || target == null || target.getClass() != BitSet.class
                || !target.isEmpty()) return null;
        return new Query(x,y,z,map,ax,ay,az,a,bx,by,bz,b);
    }

    // An output is often the next union's input. Keep one private, read-only
    // bitmap for both. Four candidates bound the work even for colliding hashes.
    // Nothing outside the cache ever receives a reference to a pooled value.
    private static int poolSlot(BitSet input) {
        int h = input.hashCode();
        int first = (h ^ (h >>> 16)) & (copies.length - 4);
        for (int i = first; i < first + 4; i++) {
            BitSet previous = copies[i];
            if (previous == null || previous.equals(input)) return i;
        }
        return -1;
    }

    // The previous join's output can already be a detached, immutable snapshot.
    // Read under the existing lock. Never admit a new bitmap on a lookup miss.
    private static BitSet detach(BitSet input) {
        if (copies != null) {
            int slot = poolSlot(input);
            if (slot >= 0 && copies[slot] != null) return copies[slot];
        }
        return copy(input);
    }

    private static BitSet share(BitSet input, boolean borrowed) {
        if (copies == null) copies = new BitSet[1 << 16];
        int i = poolSlot(input);
        if (i >= 0 && copies[i] != null) return copies[i];
        BitSet result = borrowed ? copy(input) : input;
        if (i >= 0) copies[i] = result;
        return result;
    }

    private static BitSet copy(BitSet input) {
        BitSet result = new BitSet(input.length());
        result.or(input);
        return result;
    }

    // Common axis maps (including the -1 sentinel) fit signed bytes. Preserve
    // every integer exactly on wider grids. The two Arrays.hashCode overloads
    // have identical semantics when sign extension recovers the original ints.
    private static Object compact(int[] map, int length) {
        byte[] small = new byte[length];
        for (int i=0; i<length; i++) {
            int v=map[i];
            if ((byte)v != v) return Arrays.copyOf(map,length);
            small[i]=(byte)v;
        }
        return small;
    }

    private static boolean same(int[] map, byte[] packed) {
        if (map.length != packed.length) return false;
        for (int i=0; i<map.length; i++) if (map[i] != packed[i]) return false;
        return true;
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof int[] ai) return b instanceof int[] bi ? Arrays.equals(ai,bi) : same(ai,(byte[])b);
        return b instanceof int[] bi ? same(bi,(byte[])a) : Arrays.equals((byte[])a,(byte[])b);
    }

    // A lookup borrows the call's inputs. A miss detaches the key before computing
    // the result. The game still owns the mutable inputs, even on a hash collision.
    private record Pending(Object map, BitSet left, BitSet right) {}

    public static final class Query {
        private final int x,y,z,ax,ay,az,bx,by,bz,hash;
        private final BitSet a,b;
        private final Object map;
        private Pending pending;

        private Query(int x, int y, int z, Object map, int ax, int ay, int az, BitSet a,
                      int bx, int by, int bz, BitSet b) {
            this.x=x; this.y=y; this.z=z; this.map=map;
            this.ax=ax; this.ay=ay; this.az=az; this.a=a;
            this.bx=bx; this.by=by; this.bz=bz; this.b=b;
            int mapHash = map instanceof int[] ints ? Arrays.hashCode(ints) : Arrays.hashCode((byte[])map);
            int h = ((x * 521 + y) * 521 + z) * 31 + mapHash;
            h = ((h * 521 + ax) * 521 + ay) * 521 + az;
            h = ((h * 521 + bx) * 521 + by) * 521 + bz;
            hash = (h * 31 + a.hashCode()) * 31 + b.hashCode();
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return other instanceof Query k && hash == k.hash && x == k.x && y == k.y && z == k.z
                    && ax == k.ax && ay == k.ay && az == k.az && bx == k.bx && by == k.by && bz == k.bz
                    && same(map,k.map) && a.equals(k.a) && b.equals(k.b);
        }

        public boolean restore(BitSet output, int[] bounds) {
            pending = null;
            // Keep a custom BitSet.or implementation from retaining a shared grid.
            if (output == null || output.getClass() != BitSet.class) return false;
            Value v = entries.get(this);
            if (v == null) {
                missed.increment();
                // Never populate the shared pool with unadmitted, potentially large snapshots.
                if (!full(recordSize(output))) {
                    Object axes = compact((int[])map,2*(x+y+z));
                    synchronized (entries) {
                        pending = new Pending(axes,detach(a),detach(b));
                    }
                }
                return false;
            }
            output.or(v.bits);
            System.arraycopy(v.bounds, 0, bounds, 0, 6);
            if (v.fromDisk) {
                if (!v.touched) v.touched = true;
                disk.increment();
                diskCells.add(x*y*z);
                Stats.JOIN_DISK_HIT.hit();
            } else {
                memory.increment();
                memoryCells.add(x*y*z);
                Stats.JOIN_MEMORY_HIT.hit();
            }
            return true;
        }

        public void store(BitSet output, int[] bounds) {
            Pending keyAtMiss = pending;
            pending = null;
            if (keyAtMiss == null || !same(keyAtMiss.map,map) || !keyAtMiss.left.equals(a)
                    || !keyAtMiss.right.equals(b)) return;
            if (!plain(output,x*y*z) || bounds == null || bounds.length != 6) return;
            int size = recordSize(output);
            if (full(size)) return;
            synchronized (entries) {
                if (full(size) || entries.containsKey(this)) return;
                Query key = new Query(x,y,z,keyAtMiss.map,
                        ax,ay,az,share(keyAtMiss.left,false),bx,by,bz,share(keyAtMiss.right,false));
                if (key.hash != hash || key.recordSize(output) != size) {
                    // Do not hold unbudgeted candidates if inputs changed during a join.
                    copies = null;
                    return;
                }
                entries.put(key, new Value(share(output,true), bounds.clone(), false));
                usedBytes += size;
                stored++;
                Stats.JOIN_STORED.hit();
            }
        }

        private int recordSize(BitSet output) {
            // 9 dimensions, 6 bounds, 3 word counts, map and three canonical bit arrays
            return 4 * (18 + 2*(x+y+z)) + 8 * (words(a) + words(b) + words(output));
        }
    }

    private static final class Value {
        final BitSet bits;
        final int[] bounds;
        final boolean fromDisk;
        volatile boolean touched;
        Value(BitSet bits, int[] bounds, boolean fromDisk) {
            this.bits=bits; this.bounds=bounds; this.fromDisk=fromDisk;
        }
    }

    private static int words(BitSet bits) { return (bits.length() + 63) >>> 6; }

    public static String report() {
        return "loaded=" + loaded + " stored=" + stored + " disk=" + disk.sum() + " memory=" + memory.sum()
                + " misses=" + missed.sum() + " diskCells=" + diskCells.sum() + " memoryCells=" + memoryCells.sum()
                + " bytes=" + usedBytes + " readUs=" + readNanos / 1000;
    }

    private static Path configPath() throws ReflectiveOperationException {
        // The loader's game directory can differ from user.dir. Standalone format tests have no FML.
        try {
            var fml = Class.forName("net.neoforged.fml.loading.FMLPaths");
            Path configured = (Path) fml.getMethod("get").invoke(fml.getField("CONFIGDIR").get(null));
            return configured == null ? Path.of("config") : configured;
        } catch (ClassNotFoundException standalone) {
            return Path.of("config");
        }
    }

    private static void discardImage() {
        entries.clear();
        copies = null;
        usedBytes = HEADER;
        loaded = 0;
    }

    private static Path initialize() {
        if (!Options.VOXEL_CACHE) return null;
        try {
            Path dir = configPath().resolve("fastdfucodecs");
            if (Files.isSymbolicLink(dir)) return null;
            Path path = dir.resolve("voxel-v" + VERSION + ".bin");
            if (Files.isSymbolicLink(path)) return null;
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
                long start = System.nanoTime();
                try {
                    read(path);
                    loaded = entries.size();
                } catch (IOException | RuntimeException invalid) {
                    discardImage();
                    warn("ignored",invalid);
                }
                readNanos = System.nanoTime() - start;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(VoxelCache::flush, "FastDFU voxel cache"));
            return path;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // The VM may already be shutting down when the first join runs.
            // A declined shutdown hook also disables lookups, so release the data.
            discardImage();
            warn("disabled",unavailable);
            return null;
        }
    }

    private static void warn(String action, Throwable reason) {
        System.err.println("[fastdfucodecs] voxel cache " + action + " (" + reason.getClass().getSimpleName() + ")");
    }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("Invalid voxel cache");
    }

    private static BitSet readBits(Image image, int cells) throws IOException {
        int n = image.take(4).getInt();
        require(n >= 0 && n <= (cells + 63) / 64);
        ByteBuffer in = image.take(n * 8);
        // A single occupied cell is a common right operand in block definitions.
        if (n == 1 && in.getLong(in.position()) == 1L) {
            in.position(in.position()+8);
            return image.unit;
        }
        int end = in.position()+n*8;
        require(n == 0 || in.getLong(end - 8) != 0);
        BitSet bits = BitSet.valueOf(in.asLongBuffer().limit(n));
        in.position(end);
        require(bits.length() <= cells);
        return share(bits,false);
    }

    private static int checksum(ByteBuffer data) {
        CRC32C crc = new CRC32C();
        crc.update(data.array(), HEADER, data.limit() - HEADER);
        return (int) crc.getValue();
    }

    // One bounded zlib stream for the entire image. Nearby shapes share repeated
    // rows and axis mappings. Compression happens once, only at clean shutdown.
    private static ByteBuffer encode(ByteBuffer image) {
        if (image.remaining() < 4096) return image;
        ByteBuffer packed = ByteBuffer.allocate(Math.min(16 << 20, image.remaining()));
        packed.putInt(COMPRESSED).putInt(image.remaining());
        var deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(image.duplicate());
            deflater.finish();
            while (!deflater.finished() && packed.hasRemaining()) {
                if (deflater.deflate(packed) == 0) break;
            }
            return deflater.finished() ? packed.flip() : image;
        } finally {
            deflater.end();
        }
    }

    // One sliding buffer covers the largest possible bitmap (128 KiB) plus
    // lookahead. The parser retains no slices. Entries are unobservable until
    // class initialization completes and discarded as a group on any failure.
    private static final class Image {
        final InputStream input;
        final int size;
        final ByteBuffer buffer;
        final CRC32C crc = new CRC32C();
        final BitSet unit = BitSet.valueOf(new long[]{1L});
        int filled;

        Image(InputStream input, int size) {
            this.input=input;
            this.size=size;
            buffer=ByteBuffer.allocate(Math.min(1 << 20,size)).limit(0);
        }

        ByteBuffer take(int bytes) throws IOException {
            if (buffer.remaining()<bytes) {
                buffer.compact();
                int offset=buffer.position();
                int count=Math.min(size-filled,buffer.remaining());
                require(offset+count >= bytes && input.readNBytes(buffer.array(),offset,count)==count);
                int skip=filled==0 ? HEADER : 0;
                crc.update(buffer.array(),offset+skip,count-skip);
                filled+=count;
                buffer.position(offset+count).flip();
            }
            return buffer;
        }
    }

    private static void read(Path path) throws IOException {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = channel.size();
            require(length >= HEADER && length <= MAX_BYTES);
            InputStream raw = Channels.newInputStream(channel);
            ByteBuffer header = ByteBuffer.wrap(raw.readNBytes(8));
            if (header.getInt()==COMPRESSED) {
                int size = header.getInt();
                require(size >= HEADER && size <= MAX_BYTES && length <= (16 << 20));
                var zip = new Inflater();
                try {
                    var stream = new InflaterInputStream(raw,zip,256 << 10);
                    parse(new Image(stream,size));
                    require(stream.read()==-1 && zip.finished() && zip.getRemaining()==0);
                } finally {
                    zip.end();
                }
            } else {
                channel.position(0);
                parse(new Image(raw,(int)length));
            }
            require(channel.position()==length && channel.size()==length);
        }
    }

    private static void parse(Image image) throws IOException {
        ByteBuffer in = image.take(HEADER);
        require(in.getInt() == MAGIC && in.getInt() == VERSION);
        int count = in.getInt(), expected = in.getInt();
        require(count >= 0 && count <= MAX_ENTRIES);
        int[] scratch = new int[2*3*512];
        for (int n = 0; n < count; n++) {
            in = image.take(36);
            int x=in.getInt(), y=in.getInt(), z=in.getInt();
            int ax=in.getInt(), ay=in.getInt(), az=in.getInt();
            int bx=in.getInt(), by=in.getInt(), bz=in.getInt();
            int cells=volume(x,y,z), ac=volume(ax,ay,az), bc=volume(bx,by,bz);
            require(cells >= MIN_CELLS && ac > 0 && bc > 0);
            int length=2*(x+y+z);
            in = image.take(length*4);
            for (int i=0; i<length; i++) scratch[i]=in.getInt();
            Object map = compact(scratch,length);
            BitSet a=readBits(image, ac), b=readBits(image, bc), output=readBits(image, cells);
            in = image.take(24);
            int[] bounds = new int[6];
            for (int i=0; i<6; i++) bounds[i]=in.getInt();
            for (int d=0; d<3; d++) {
                int lo=bounds[d], hi=bounds[d+3], size=d==0 ? x : d==1 ? y : z;
                require(output.isEmpty() ? lo == Integer.MAX_VALUE && hi == Integer.MIN_VALUE
                        : lo >= 0 && hi >= lo && hi < size);
            }
            var key = new Query(x,y,z,map,ax,ay,az,a,bx,by,bz,b);
            require(entries.putIfAbsent(key, new Value(output,bounds,true)) == null);
        }
        require(image.filled==image.size && !in.hasRemaining() && (int)image.crc.getValue()==expected);
        usedBytes = image.size;
    }

    private static void writeBits(ByteBuffer out, BitSet bits) {
        long[] words = bits.toLongArray();
        out.putInt(words.length);
        for (long word : words) out.putLong(word);
    }

    private static ByteBuffer snapshot() {
        synchronized (entries) {
            if (stored == 0) {
                if (!capacityMiss) return null;
                // A completely reused image has nothing to evict. Avoid both the
                // 64 MiB output buffer and all temporary serialized bit arrays.
                boolean stale = false;
                for (Value value : entries.values()) {
                    if (value.fromDisk && !value.touched) { stale = true; break; }
                }
                if (!stale) return null;
            }
            ByteBuffer out = ByteBuffer.allocate(usedBytes);
            out.position(HEADER);
            int count=0;
            for (var entry : entries.entrySet()) {
                Query key = entry.getKey();
                Value value = entry.getValue();
                if (value.fromDisk && !value.touched) continue;
                out.putInt(key.x).putInt(key.y).putInt(key.z);
                out.putInt(key.ax).putInt(key.ay).putInt(key.az);
                out.putInt(key.bx).putInt(key.by).putInt(key.bz);
                if (key.map instanceof byte[] packed) {
                    for (byte pos : packed) out.putInt(pos);
                } else {
                    for (int pos : (int[]) key.map) out.putInt(pos);
                }
                writeBits(out,key.a);
                writeBits(out,key.b);
                writeBits(out,value.bits);
                for (int v : value.bounds) out.putInt(v);
                count++;
            }
            if (stored == 0 && count == loaded) return null;
            out.flip();
            out.putInt(MAGIC).putInt(VERSION).putInt(count).putInt(checksum(out));
            return out.rewind();
        }
    }

    private static void flush() {
        try {
            ByteBuffer data = snapshot();
            if (data == null) return;
            data = encode(data);
            Path dir = Files.createDirectories(file.getParent());
            if (Files.isSymbolicLink(dir) || Files.isSymbolicLink(file)) return;
            Path tmp = Files.createTempFile(dir, "voxel-", ".tmp");
            try {
                try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    while (data.hasRemaining()) channel.write(data);
                    channel.force(true);
                }
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            warn("write skipped",failure);
        }
    }
}

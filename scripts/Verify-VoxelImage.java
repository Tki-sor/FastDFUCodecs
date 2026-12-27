import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.zip.CRC32C;

/**
 * JDK 21+. Run with java scripts/Verify-VoxelImage.java path/to/voxel-v1.bin
 * Independent, read-only check of the FDVX v1 image. No game or mod classes are loaded.
 */
class VerifyVoxelImage {
    private int entries, duplicates, badBounds, badRecords;
    private long voxels, badBits;
    private String crc = "unchecked";

    private static void require(boolean valid, String error) throws IOException {
        if (!valid) throw new IOException(error);
    }

    private record Size(int x, int y, int z) {
        static Size read(ByteBuffer in) throws IOException {
            Size s = new Size(in.getInt(), in.getInt(), in.getInt());
            require(s.x > 0 && s.x <= 512 && s.y > 0 && s.y <= 512 && s.z > 0 && s.z <= 512,
                    "invalid_axis_size");
            require(s.cells() <= (1 << 20), "oversize_grid");
            return s;
        }

        int cells() { return x * y * z; }
    }

    private record Grid(Size size, long[] words) {
        static Grid read(ByteBuffer in, Size size) throws IOException {
            int count = in.getInt();
            require(count >= 0 && count <= (size.cells() + 63) / 64, "invalid_word_count");
            long[] words = new long[count];
            for (int i = 0; i < count; i++) words[i] = in.getLong();
            if (count != 0) {
                long last = words[count - 1];
                require(last != 0, "noncanonical_words");
                require(count * 64 - Long.numberOfLeadingZeros(last) <= size.cells(), "bits_outside_grid");
            }
            return new Grid(size, words);
        }

        boolean bit(int i) {
            int word = i >>> 6;
            return word < words.length && (words[word] & (1L << (i & 63))) != 0;
        }

        // Reproduce DiscreteVoxelShape.isFullWide and BitSetDiscreteVoxelShape.getIndex.
        boolean full(int x, int y, int z) {
            if (x < 0 || x >= size.x || y < 0 || y >= size.y || z < 0 || z >= size.z) return false;
            return bit((x * size.y + y) * size.z + z);
        }
    }

    private void check(ByteBuffer in, HashSet<ByteBuffer> keys) throws IOException {
        int start = in.position();
        Size size = Size.read(in), left = Size.read(in), right = Size.read(in);
        require(size.cells() >= 1024 && size.x * size.y >= 4, "ineligible_grid");
        // Each axis lists one pair of input indices per merged cell, in X, Y, Z order.
        int[][] a = {new int[size.x], new int[size.y], new int[size.z]};
        int[][] b = {new int[size.x], new int[size.y], new int[size.z]};
        for (int axis = 0; axis < 3; axis++) {
            for (int i = 0; i < a[axis].length; i++) {
                a[axis][i] = in.getInt();
                b[axis][i] = in.getInt();
            }
        }
        Grid first = Grid.read(in, left), second = Grid.read(in, right);
        // Dimensions, maps and canonical input words form the complete key. Equal
        // hashes alone are not sufficient. Exclude output words and bounds.
        boolean duplicate = !keys.add(in.slice(start, in.position() - start).asReadOnlyBuffer());
        if (duplicate) duplicates++;
        Grid result = Grid.read(in, size);
        int[] expected = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                          Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        int index = 0;
        long priorBits = badBits;
        for (int x = 0; x < size.x; x++) {
            for (int y = 0; y < size.y; y++) {
                for (int z = 0; z < size.z; z++) {
                    boolean occupied = first.full(a[0][x], a[1][y], a[2][z])
                                     | second.full(b[0][x], b[1][y], b[2][z]);
                    if (result.bit(index++) != occupied) badBits++;
                    if (!occupied) continue;
                    expected[0] = Math.min(expected[0], x);
                    expected[1] = Math.min(expected[1], y);
                    expected[2] = Math.min(expected[2], z);
                    // Vanilla adds one to these inclusive maxima *after* the cached traversal.
                    expected[3] = Math.max(expected[3], x);
                    expected[4] = Math.max(expected[4], y);
                    expected[5] = Math.max(expected[5], z);
                }
            }
        }
        voxels += index;
        int priorBounds = badBounds;
        for (int bound : expected) if (bound != in.getInt()) badBounds++;
        if (duplicate || badBits != priorBits || badBounds != priorBounds) badRecords++;
        entries++;
    }

    private void verify(Path path) throws IOException {
        ByteBuffer in;
        try (var file = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long bytes = file.size();
            require(bytes >= 16 && bytes <= 64L * 1024 * 1024, "invalid_length");
            in = ByteBuffer.allocate((int) bytes).order(ByteOrder.BIG_ENDIAN);
            while (in.hasRemaining()) require(file.read(in) > 0, "short_read");
            in.flip();
        }
        if (in.getInt(0) == 0x4644565a) {
            int size = in.getInt(4);
            require(size >= 16 && size <= 64 * 1024 * 1024 && in.limit() <= (16 << 20), "invalid_packed_length");
            byte[] plain = new byte[size];
            try (var stream = new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(in.array(),8,in.limit()-8))) {
                require(stream.readNBytes(plain,0,size) == size && stream.read() == -1, "wrong_expanded_size");
            }
            in=ByteBuffer.wrap(plain);
        }
        require(in.getInt() == 0x46445658 && in.getInt() == 1, "invalid_header");
        int count = in.getInt();
        require(count >= 0 && count <= 32_768, "invalid_entry_count");
        long expected = Integer.toUnsignedLong(in.getInt());
        CRC32C checksum = new CRC32C();
        checksum.update(in.slice());
        crc = checksum.getValue() == expected ? "ok" : "mismatch";
        require(checksum.getValue() == expected, "bad_crc");
        var keys = new HashSet<ByteBuffer>();
        for (int n = 0; n < count; n++) check(in, keys);
        require(!in.hasRemaining(), "trailing_bytes");
    }

    public static void main(String[] args) {
        var test = new VerifyVoxelImage();
        String problem = null;
        try {
            require(args.length == 1, "expected_one_image");
            test.verify(Path.of(args[0]));
        } catch (BufferUnderflowException e) {
            problem = "truncated_record";
        } catch (IOException | RuntimeException e) {
            // Path information and raw exception text must not enter published results.
            problem = e.getClass() == IOException.class && e.getMessage() != null
                    && e.getMessage().matches("[a-z_]+") ? e.getMessage() : e.getClass().getSimpleName();
        }
        int errors = test.badRecords + (problem == null ? 0 : 1);
        System.out.println("FDVX-v1 crc32c=" + test.crc + " entries=" + test.entries + " voxels=" + test.voxels
                + " duplicates=" + test.duplicates + " bitErrors=" + test.badBits + " boundErrors=" + test.badBounds
                + " errors=" + errors + (problem == null ? "" : " failure=" + problem));
        if (errors != 0) System.exit(1);
    }
}

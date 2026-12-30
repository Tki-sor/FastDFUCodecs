package dev.fastdfu;

import java.util.Arrays;

/**
 * One table per Fettle TypeIndex. Its original builder is single threaded.
 * All mutations happen there, before publication. Readers allocate no rows.
 * Flat indices remain authoritative even for a carry into the next row.
 */
public final class RecipeArena {
    private static final int INITIAL = 12;
    private static final int LIMIT_PERCENT = 50;
    private static final int MIN_LENGTH = 1 << 17;
    private static final int GROUP_SHIFT = 10;
    private static final int GROUP = 1 << GROUP_SHIFT;

    private final int length;
    private final int stride;
    private final int rowCount;
    private final long[][][] rows;
    private final long[] verify;

    private RecipeArena(int length, int words) {
        this.length = length;
        // Ordinary tables use one entry per item. Split very wide tables
        // so a single write cannot turn an enormous row into a dense array.
        this.stride = words <= 2048 ? words : 1024;
        this.rowCount = (length - 1) / stride + 1;
        this.rows = new long[((rowCount - 1) >>> GROUP_SHIFT) + 1][][];
        this.verify = Options.VERIFY_RECIPE_ARENA ? new long[length] : null;
        Stats.RECIPE_TABLES.hit();
        Stats.RECIPE_DENSE_WORDS.add(length);
    }

    // The patch leaves the original IMUL and NEWARRAY in place. All wrapped
    // products (including positive ones) and VM-limit lengths stay dense.
    public static RecipeArena create(int length, int items, int words) {
        if (words < 64 || length < MIN_LENGTH || length > Integer.MAX_VALUE - 8
                || length != (long) Math.max(1, items) * words) return null;
        return new RecipeArena(length, words);
    }

    public static int denseLength(int length, RecipeArena table) {
        return table == null ? length : 0;
    }

    // The original int arithmetic can carry across rows, including for
    // unexpected arguments. Only the final linear index was bounds-checked.
    public static void mark(RecipeArena table, long[] dense, int index, long mask) {
        if (table == null) dense[index] |= mask;
        else table.write(index, mask);
    }

    private void check(int index) {
        if (index < 0 || index >= length)
            throw new ArrayIndexOutOfBoundsException("Index " + index + " out of bounds for length " + length);
    }

    // Sparse layout: header, followed by (local offset, bits) pairs.
    // The header holds the last offset in its upper half and the number
    // of live pairs in its lower half. Every sparse array is shorter than
    // stride. A full-length array is always a plain dense bitmap.
    private long[] promote(long[] data, int count) {
        long[] dense = new long[stride];
        for (int i = 1; i <= 2 * count; i += 2) dense[(int) data[i]] = data[i + 1];
        Stats.RECIPE_PAGE_WORDS.add(stride);
        return dense;
    }

    private void write(int index, long mask) {
        check(index);
        int row = index / stride;
        int offset = index - row * stride;
        int group = row >>> GROUP_SHIFT;
        int slot = row & (GROUP - 1);
        long[][] bucket = rows[group];
        if (bucket == null) {
            bucket = new long[Math.min(GROUP, rowCount - (group << GROUP_SHIFT))][];
            rows[group] = bucket;
        }
        long[] data = bucket[slot];
        if (data == null) {
            data = new long[2 * INITIAL + 1];
            data[0] = ((long) offset << 32) | 1L;
            data[1] = offset;
            data[2] = mask;
            bucket[slot] = data;
            Stats.RECIPE_PAGES.hit();
            Stats.RECIPE_PAGE_WORDS.add(data.length);
        } else if (data.length == stride) {
            data[offset] |= mask;
        } else {
            long header = data[0];
            int last = (int) (header >>> 32);
            int count = (int) header;
            if (offset == last) {
                data[2 * count] |= mask;
            } else if (offset < last || (2 * count + 1 == data.length
                    && (4 * count + 1) * 100 >= stride * LIMIT_PERCENT)) {
                // Out-of-order or crowded rows use the original dense OR.
                data = promote(data, count);
                data[offset] |= mask;
                bucket[slot] = data;
            } else {
                if (2 * count + 1 == data.length) {
                    data = Arrays.copyOf(data, 4 * count + 1);
                    bucket[slot] = data;
                    Stats.RECIPE_PAGE_WORDS.add(data.length);
                }
                data[2 * count + 1] = offset;
                data[2 * count + 2] = mask;
                data[0] = ((long) offset << 32) | (count + 1);
            }
        }
        if (verify != null) {
            verify[index] |= mask;
            Stats.RECIPE_MARK_CHECK.hit();
            if (verify[index] != word(index)) mismatch();
        }
    }

    // Return the initial word number for the existing dense OR loop. No
    // changes to Fettle's config check, arraycopy, slot callbacks or tail.
    public static int merge(RecipeArena table, long[] dst, int base, int words) {
        if (table == null || words <= 0) return 0;
        if (table.verify == null) table.read(dst, base, words);
        else table.checkedRead(dst, base, words);
        return words;
    }

    // Diagnostics only. Compare the same row implementation used in normal
    // runs with the original OR over a copy of the incoming scratch prefix.
    // Do not share scratch between readers or replay any slot callback.
    private void checkedRead(long[] dst, int base, int words) {
        if (base < 0 || base > length - words || dst == null || dst.length < words) {
            read(dst, base, words);
            return;
        }
        long[] expected = Arrays.copyOf(dst, words);
        for (int i = 0; i < words; i++) expected[i] |= verify[base + i];
        read(dst, base, words);
        Stats.RECIPE_READ_CHECK.hit();
        if (!Arrays.equals(expected, 0, words, dst, 0, words)) mismatch();
    }

    private static void mismatch() {
        Stats.RECIPE_MISMATCH.hit();
        throw new AssertionError("Fettle recipe arena verification failed");
    }

    private long[] rowAt(int row) {
        long[][] group = rows[row >>> GROUP_SHIFT];
        return group == null ? null : group[row & (GROUP - 1)];
    }

    private void read(long[] dst, int base, int words) {
        if (base < 0 || base > length - words || dst == null || dst.length < words) {
            // Preserve partial writes and fault order for malformed slices.
            for (int i = 0; i < words; i++) dst[i] |= word(base + i);
            return;
        }
        int row = base / stride;
        int first = base - row * stride;
        if (first == 0 && words == stride) {
            long[] data = rowAt(row);
            if (data == null) return;
            if (data.length == stride) {
                for (int i = 0; i < words; i++) dst[i] |= data[i];
            } else {
                int end = 2 * (int) data[0];
                for (int i = 1; i < end; i += 2) dst[(int) data[i]] |= data[i + 1];
            }
            return;
        }
        for (int pos = 0; pos < words; first = 0) {
            int n = Math.min(stride - first, words - pos);
            long[] data = rowAt(row++);
            if (data != null) {
                if (data.length == stride) {
                    for (int i = 0; i < n; i++) dst[pos + i] |= data[first + i];
                } else {
                    int end = 2 * (int) data[0];
                    for (int i = 1; i < end; i += 2) {
                        int relative = (int) data[i] - first;
                        if (relative >= n) break;
                        if (relative >= 0) dst[pos + relative] |= data[i + 1];
                    }
                }
            }
            pos += n;
        }
    }

    private long word(int index) {
        check(index);
        int row = index / stride;
        int offset = index - row * stride;
        long[] data = rowAt(row);
        if (data == null) return 0L;
        if (data.length == stride) return data[offset];
        for (int i = 2 * (int) data[0]; i > 0; i -= 2) {
            int key = (int) data[i - 1];
            if (key == offset) return data[i];
            if (key < offset) break;
        }
        return 0L;
    }
}

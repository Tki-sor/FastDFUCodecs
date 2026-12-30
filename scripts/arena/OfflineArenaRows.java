package dev.fastdfu;

import java.util.Arrays;

/** Offline only. The caller supplies an independently accumulated dense OR
 * oracle and a merge adapter bound to one freshly replayed, paged arena.
 * No game classes, registry, saved data, files or retained table references.
 */
public final class OfflineArenaRows {
    private OfflineArenaRows() {}

    @FunctionalInterface
    public interface Merge {
        int into(long[] scratch, int base, int words);
    }
    public record Report(int rows, int wordsPerRow, long nonzeroWords,
                         long setBits, long offlineMerges) {}

    private static final long TAIL0 = 0xfca9_7832_190c_9c6dL;
    private static final long TAIL1 = ~TAIL0;
    private static final class Mismatch extends AssertionError {
        Mismatch(String message) { super(message); }
    }
    private static void compare(Merge fn, long[] result, long[] expected,
                                int base, int words, String phase) {
        if (fn.into(result, base, words) != words)
            throw new Mismatch("paged path not taken");
        if (!Arrays.equals(result, expected)) throw new Mismatch(phase);
    }

    /** rows = Math.max(1, itemCount) from THIS table's header. */
    public static Report verify(long[] dense, int rows, int words, Merge fn) {
        if (rows < 1 || words < 1 || (long) rows * words != dense.length)
            throw new IllegalArgumentException("invalid table dimensions");
        int size = Math.addExact(words, 2);
        long[] result = new long[size], expected = new long[size];
        long nonzero = 0, bits = 0;
        for (int row = 0, base = 0; row < rows; row++, base += words) {
            // A nonzero seed alone can hide missing or misaddressed bits.
            Arrays.fill(result, 0, words, 0L);
            result[words] = expected[words] = TAIL0;
            result[words + 1] = expected[words + 1] = TAIL1;
            System.arraycopy(dense, base, expected, 0, words);
            compare(fn, result, expected, base, words, "zero-seed content or tail");

            // A zero seed alone cannot distinguish OR from a plain copy.
            for (int i = 0; i < words; i++) {
                long v = dense[base + i];
                if (v != 0) nonzero++;
                bits += Long.bitCount(v);
                long seed = Long.rotateLeft(TAIL0, base + i);
                result[i] = seed;
                expected[i] = seed | v;
            }
            compare(fn, result, expected, base, words, "seeded OR or tail");

            // Keep the previous result. Cross the last/first boundary as well.
            int other = row == 0 ? dense.length - words : base - words;
            for (int i = 0; i < words; i++) expected[i] |= dense[other + i];
            compare(fn, result, expected, other, words, "consecutive OR or tail");
        }
        return new Report(rows, words, nonzero, bits, 3L * rows);
    }

    // Tiny self-test of the comparator. This does not exercise RecipeArena.
    public static void main(String[] args) {
        long[] raw = new long[3 * 65];
        raw[0] = 1L;
        raw[31] = Long.MIN_VALUE;
        raw[32] = 5L;
        raw[64] = -1L;
        raw[194] = 8L;
        int rejected = 0;
        for (int fault = 0; fault <= 6; fault++) {
            int variant = fault;
            int[] calls = {0};
            try {
                Report r = verify(raw, 3, 65, (dst, base, n) -> {
                    if (variant == 1) return 0;
                    if (variant == 2) base &= ~31;
                    for (int i = 0; i < n; i++) {
                        if (variant == 3 && i == n - 1) continue;
                        if (variant == 4) dst[i] = raw[base + i];
                        else dst[i] |= raw[base + i];
                    }
                    if (variant == 5) dst[n] = 0;
                    if (variant == 6 && ++calls[0] % 3 == 0) dst[0] ^= 1L;
                    return n;
                });
                if (variant != 0 || r.nonzeroWords() != 5 || r.setBits() != 69 || r.offlineMerges() != 9)
                    throw new AssertionError("comparator control");
            } catch (Mismatch bad) {
                if (variant == 0) throw bad;
                rejected++;
            }
        }
        if (rejected != 6) throw new AssertionError("missing negative control");
        System.out.println("offline comparator controls=6 rejected=6");
    }
}

package dev.fastdfu;

/**
 * Equal-alpha branch of Sodium 0.8.13 only. The original method computes each
 * channel independently. Use it to populate the finite domain, including its
 * exact rounding, without copying texture data or implementing a color curve.
 */
public final class MipColors {
    @FunctionalInterface public interface Blend {
        int apply(int first, int second, int alpha);
    }

    private record Table(Blend source, byte[] channel) {}
    private static volatile Table table;
    private static final Table DISABLED = new Table(null, null);
    private MipColors() {}

    private static synchronized Table initialize(Blend source) {
        if (table != null) return table;
        byte[] values = new byte[1 << 16];
        for (int pair = 0; pair < values.length; ++pair) {
            int x = pair >>> 8, y = pair & 255;
            int alpha = (x ^ y) & 255;
            int a = (alpha << 24) | (x * 0x010101);
            int b = (alpha << 24) | (y * 0x010101);
            int result = source.apply(a, b, alpha);
            int value = result & 255;
            if (((alpha << 24) | (value * 0x010101)) != result) {
                disable();
                return DISABLED;
            }
            values[pair] = (byte) value;
        }
        Stats.MIP_TABLE.hit();
        return table = new Table(source, values);
    }

    private static synchronized void disable() {
        if (table != DISABLED) {
            table = DISABLED;
            Stats.MIP_MISMATCH.hit();
            System.err.println("[fastdfucodecs] unexpected channel result, restoring mipmap blending");
        }
    }

    public static int average(int a, int b, int alpha, Blend original) {
        Table state = table;
        if (state == null) state = initialize(original);
        if (state.source != original) return original.apply(a, b, alpha);
        byte[] map = state.channel;
        int red = map[((a & 255) << 8) | (b & 255)] & 255;
        int green = map[(a & 0xff00) | ((b >>> 8) & 255)] & 255;
        int blue = map[((a >>> 8) & 0xff00) | ((b >>> 16) & 255)] & 255;
        int result = red | (green << 8) | (blue << 16) | (alpha << 24);
        if (Options.VERIFY_MIP_COLORS) {
            int reference = original.apply(a, b, alpha);
            Stats.MIP_CHECKED.hit();
            if (result != reference) {
                disable();
                return reference;
            }
        }
        return result;
    }
}

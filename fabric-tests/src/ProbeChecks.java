package dev.fastdfuprobe;

/** The test harness only observes diagnostics. All decoding goes through ordinary DFU APIs. */
final class ProbeChecks {
    static final int THRESHOLD = 256;
    private static final boolean DISABLED = "false".equals(System.getProperty("fastdfucodecs.enabled"));

    static {
        if ((!DISABLED && System.getProperty("fastdfucodecs.enabled") != null)
                || System.getProperty("fastdfucodecs.threshold") != null) {
            throw new AssertionError("The default-on run must not set enabled or threshold");
        }
    }

    static long counter(String name) throws ReflectiveOperationException {
        var stats = Class.forName("dev.fastdfu.Stats");
        return (long) stats.getMethod("count").invoke(stats.getField(name).get(null));
    }

    static long snapshot(String stage) throws ReflectiveOperationException {
        var stats = Class.forName("dev.fastdfu.Stats");
        System.out.println("[packs] " + stage + " " + stats.getMethod("summary").invoke(null));
        if (DISABLED && (counter("FACTORY") != 0 || counter("EXECUTED") != 0
                || counter("LINKED") != 0 || counter("MERGED") != 0 || counter("JSON_READER") != 0
                || counter("CRI_HIT") != 0 || counter("CRI_MISS") != 0 || counter("CRI_SKIP") != 0
                || counter("SUPPORT_GRID") != 0 || counter("SUPPORT_FALLBACK") != 0)) {
            throw new AssertionError("Unexpected hook in disabled mode at " + stage);
        }
        return counter("EXECUTED");
    }

    static void checkLoad(long executed) {
        // All 384 placed features use the same ClampedNormalInt codec. The threshold call links it.
        if (DISABLED ? executed != 0 : executed < 384 - THRESHOLD + 1) {
            throw new AssertionError("Unexpected automatic worldgen calls " + executed);
        }
    }
}

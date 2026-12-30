package dev.fastdfu;

import java.util.concurrent.ConcurrentHashMap;

/** Cache only Curios' immutable ItemTags keys. Membership is always checked on the live stack. */
public final class SlotTags {
    private SlotTags() {}

    private static final int MAX_SLOTS = 256;
    private static final ConcurrentHashMap<String,Object> keys = new ConcurrentHashMap<>();
    private static volatile boolean bypass;

    /** A shared cache can see different definitions of the same TagKey binary name. */
    public static Object find(String path, Class<?> expected) {
        if (path == null || bypass) return null;
        Object key = keys.get(path);
        return key != null && key.getClass() == expected ? key : null;
    }

    /** Compare identity, not just equality. Only enabled for diagnostic launches. */
    public static Object verify(Object cached,Object live) {
        Stats.SLOT_VERIFIED.hit();
        if (cached == live) {
            Stats.SLOT_HIT.hit();
        } else {
            Stats.SLOT_MISMATCH.hit();
            boolean report;
            synchronized (keys) {
                report = !bypass;
                bypass = true;
                keys.clear();
            }
            if (report) {
                // A redirected stream may re-enter tag lookup or reject this message.
                try { System.err.println("[fastdfucodecs] slot tag changed; restoring uncached lookups"); }
                catch (RuntimeException ignored) { /* Keep the live factory result. */ }
            }
        }
        return live;
    }

    public static void remember(String path,Object key) {
        // Leave mod-specific path validation, invalid keys and unusually long paths alone.
        if (key == null || path == null || path.isEmpty() || path.length() > 128 || keys.size() >= MAX_SLOTS) return;
        for (int i=0;i<path.length();i++) {
            char c=path.charAt(i);
            if (!(c>='a' && c<='z' || c>='0' && c<='9' || c=='-' || c=='_' || c=='.' || c=='/')) return;
        }
        synchronized (keys) {
            if (!bypass && keys.size()<MAX_SLOTS && keys.putIfAbsent(path,key)==null) Stats.SLOT_STORE.hit();
        }
    }
}

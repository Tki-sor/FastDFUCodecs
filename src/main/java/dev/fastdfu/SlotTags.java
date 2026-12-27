package dev.fastdfu;

import java.util.concurrent.ConcurrentHashMap;

/** Cache only Curios' immutable ItemTags keys. Membership is always checked on the live stack. */
public final class SlotTags {
    private SlotTags() {}

    private static final int MAX_SLOTS = 256;
    private static final ConcurrentHashMap<String,Object> keys = new ConcurrentHashMap<>();

    public static Object find(String path) {
        if (path == null) return null;
        Object key = keys.get(path);
        if (key != null) Stats.SLOT_HIT.hit();
        return key;
    }

    public static void remember(String path,Object key) {
        // Leave mod-specific path validation, invalid keys and unusually long paths alone.
        if (key == null || path == null || path.isEmpty() || path.length() > 128 || keys.size() >= MAX_SLOTS) return;
        for (int i=0;i<path.length();i++) {
            char c=path.charAt(i);
            if (!(c>='a' && c<='z' || c>='0' && c<='9' || c=='-' || c=='_' || c=='.' || c=='/')) return;
        }
        synchronized (keys) {
            if (keys.size()<MAX_SLOTS && keys.putIfAbsent(path,key)==null) Stats.SLOT_STORE.hit();
        }
    }
}

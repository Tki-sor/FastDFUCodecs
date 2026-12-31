package dev.fastdfu;

import java.util.Map;
import java.util.TreeMap;

/** Preserve Map.put's return value. GameRules checks for a duplicate after the original replacement. */
public final class RuleWrites {
    private RuleWrites() {}

    public static Object put(Map<Object,Object> table, Object key, Object value) {
        if (!(table instanceof TreeMap) || table.getClass() != TreeMap.class) {
            return table.put(key, value);
        }
        if (Options.DIAGNOSTICS) Stats.RULE_WRITE.hit();
        // Twilight Forest can register independent rules concurrently. Serialize only the actual
        // write, with no calls to suppliers or mod callbacks added inside the critical section.
        synchronized (table) {
            return table.put(key, value);
        }
    }
}

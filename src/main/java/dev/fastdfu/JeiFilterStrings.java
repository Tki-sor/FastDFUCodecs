package dev.fastdfu;

import java.util.ArrayList;
import java.util.List;

/** MezzConfig's unquoted scalar alphabet. Does not retain values or config objects. */
public final class JeiFilterStrings {
    private static final boolean[] SAFE = new boolean[128];
    private static final Class<?> SMALL = List.of("").getClass();
    private static final Class<?> MANY = List.of().getClass();

    static {
        for (char c = 'A'; c <= 'Z'; c++) SAFE[c] = true;
        for (char c = 'a'; c <= 'z'; c++) SAFE[c] = true;
        for (char c = '0'; c <= '9'; c++) SAFE[c] = true;
        for (char c : "_.:+/-".toCharArray()) SAFE[c] = true;
    }

    private JeiFilterStrings() {}

    private static boolean plain(Object value) {
        if (!(value instanceof String s) || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= SAFE.length || !SAFE[c]) return false;
        }
        return true;
    }

    public static boolean unquoted(Object value) {
        if (!plain(value)) return false;
        Stats.JEI_STRING_FAST.hit();
        return true;
    }

    private static boolean immutable(Object value) {
        return value != null && (value.getClass() == SMALL || value.getClass() == MANY);
    }

    // Only the pinned private validateSerializedIdentities(List) passes these
    // groups. Its only single ArrayList comes from the unescaped local copy in
    // getDistinctValues. Never ask a caller-supplied collection for its elements.
    public static boolean identityGroups(List<?> groups) {
        if (!immutable(groups)) return false;
        int n = groups.size();
        if (n != 1 && n != 3 && n != 4) return false;
        long count = 0;
        for (int i = 0; i < n; i++) {
            if (!(groups.get(i) instanceof List<?> values)
                    || !(immutable(values) || (n == 1 && values.getClass() == ArrayList.class))) return false;
            int length = values.size();
            for (int j = 0; j < length; j++) if (!plain(values.get(j))) return false;
            count += length;
        }
        // Both original maps implement the same String -> String relation.
        // Equal values have equal serialized identities and vice versa, even
        // when different entries collide in String.hashCode().
        Stats.JEI_STRING_FAST.add(count);
        Stats.JEI_GROUPS.hit();
        return true;
    }
}

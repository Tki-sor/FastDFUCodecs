package dev.fastdfu;

/** MezzConfig's unquoted scalar alphabet. Does not retain values or config objects. */
public final class JeiFilterStrings {
    private static final boolean[] SAFE = new boolean[128];

    static {
        for (char c = 'A'; c <= 'Z'; c++) SAFE[c] = true;
        for (char c = 'a'; c <= 'z'; c++) SAFE[c] = true;
        for (char c = '0'; c <= '9'; c++) SAFE[c] = true;
        for (char c : "_.:+/-".toCharArray()) SAFE[c] = true;
    }

    private JeiFilterStrings() {}

    public static boolean unquoted(Object value) {
        if (!(value instanceof String s) || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= SAFE.length || !SAFE[c]) return false;
        }
        Stats.JEI_STRING_FAST.hit();
        return true;
    }
}

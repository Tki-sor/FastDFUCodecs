package dev.fastdfu;

import com.google.common.base.Joiner;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Render the exact relative UnionPath that vanilla has already computed. */
public final class PackPaths {
    private static final String TYPE = "cpw.mods.niofs.union.UnionPath";
    private static final String MODULE = "cpw.mods.securejarhandler";
    private static final String UNION_HASH = "dcf7c552e2f3a59ad0d3bab64ed5d91717a49087ea7042f859415b2bbf8fcdcf";
    private static final String JOINER_HASH = "3aef0fe52e71f039877674d44c4a00452c81718d24c2f308b948c77b4be906ae";
    private static final Class<?> KNOWN = Options.PACK_PATHS ? known() : null;
    private static volatile Joiner slash;
    private static volatile boolean rejected;
    private PackPaths() {}

    private static boolean matches(Class<?> type, String digest) throws IOException, NoSuchAlgorithmException {
        try (var in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            if (in == null) return false;
            var bytes = in.readNBytes(64 * 1024);
            return bytes.length < 64 * 1024 && HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)).equals(digest);
        }
    }

    private static Class<?> known() {
        try {
            // Use only the boot module. A path with the same name in a game or test loader is unrelated.
            var module = ModuleLayer.boot().findModule(MODULE).orElse(null);
            if (module == null) return null;
            Class<?> type = Class.forName(module, TYPE);
            if (type != null && type.getModule() == module && Path.class.isAssignableFrom(type)
                    && matches(type, UNION_HASH) && matches(Joiner.class, JOINER_HASH)) return type;
        } catch (IOException | NoSuchAlgorithmException | RuntimeException | LinkageError ignored) {
            // Unreadable, replaced or absent dependency. Keep the existing join.
        }
        return null;
    }

    private static boolean separator(Joiner value) {
        if (value == null || value.getClass() != Joiner.class) return false;
        if (value == slash) return true;
        // An additional runtime guard in case a later transformer changes the static field.
        if (slash != null || !"/".equals(value.join("", ""))) return false;
        slash = value;
        return true;
    }

    public static String join(Joiner joiner, Iterable<?> input) {
        if (KNOWN != null && !rejected && input instanceof Path path && path.getClass() == KNOWN
                && !path.isAbsolute() && separator(joiner)) {
            // Its iterator calls getName(i) for each segment. For this relative path, toString
            // joins the very same elements with '/' and does not normalize or resolve anything.
            String text = path.toString();
            if (Options.DIAGNOSTICS) Stats.PACK_PATH.hit();
            if (Options.VERIFY_PACK_PATHS) {
                String expected = joiner.join(input);
                Stats.PACK_PATH_CHECK.hit();
                if (!expected.equals(text)) {
                    rejected = true;
                    Stats.PACK_PATH_MISMATCH.hit();
                }
                return expected;
            }
            return text;
        }
        if (Options.DIAGNOSTICS) Stats.PACK_PATH_FALLBACK.hit();
        return joiner.join(input);
    }
}

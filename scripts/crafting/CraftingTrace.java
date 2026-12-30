package fastdfuprobe.atm;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Optional local capture. Invoked only by the copied, post-timing JEI probe. */
final class CraftingTrace implements Closeable {
    static final int MAGIC = 0x46444A31; // FDJ1
    static final String TYPE = "minecraft:crafting";
    private final DataOutputStream out;
    private final Map<String,Integer> ids = new HashMap<>();

    private CraftingTrace(OutputStream output) {
        out = new DataOutputStream(new BufferedOutputStream(output, 65536));
    }

    static CraftingTrace open() throws IOException {
        Path marker = Path.of(".fastdfu-test");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                || !Files.readString(marker).strip().equals("fastdfu benchmark")
                || !Files.isRegularFile(Path.of("saves/benchmark/level.dat"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Use an isolated ATM10 world");
        return start(Files.newOutputStream(Path.of("crafting-links.fdj"), StandardOpenOption.CREATE_NEW));
    }

    static CraftingTrace start(OutputStream output) throws IOException {
        CraftingTrace trace = new CraftingTrace(output);
        try {
            trace.out.writeInt(MAGIC);
            return trace;
        } catch (IOException e) {
            try { trace.close(); } catch (IOException more) { e.addSuppressed(more); }
            throw e;
        }
    }

    // Capture exactly the sorted holder IDs that feed the original inventory digest.
    void records(List<String> sorted) throws IOException {
        out.writeByte(1);
        out.writeInt(sorted.size());
        for (String id : sorted) {
            out.writeUTF(id);
            ids.putIfAbsent(id, ids.size());
        }
    }

    void row(String role) throws IOException {
        out.writeByte(2);
        out.writeUTF(role);
    }

    // Entries arrive in the hash table's native order. The offline reader sorts
    // the item IDs within each original row. Duplicate recipe links are retained.
    void item(String item, List<String> sorted) throws IOException {
        out.writeByte(3);
        out.writeUTF(item);
        out.writeInt(sorted.size());
        for (String id : sorted) {
            Integer code = ids.get(id);
            if (code == null) {
                // Some recipe holders may be visible only through the index.
                out.writeInt(-1);
                out.writeUTF(id);
                ids.put(id, ids.size());
            } else {
                out.writeInt(code);
            }
        }
    }

    // Emit the end marker only after the complete JEI inspection succeeded.
    void finish() throws IOException {
        out.writeByte(0);
    }

    @Override public void close() throws IOException { out.close(); }
}

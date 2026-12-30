package fastdfuprobe.atm;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;

/** Offline only. Reconstruct the two original SHA-256 digests before comparing. */
public final class CompareCrafting {
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern ROLE = Pattern.compile("[A-Z_][A-Z0-9_]*");
    private static final int MAX_IDS = 1_000_000;
    private static final int MAX_LINKS = 10_000_000;
    private static final HexFormat HEX = HexFormat.of();

    record Item(String role, int row, String id) implements Comparable<Item> {
        @Override public int compareTo(Item other) {
            int k = role.compareTo(other.role);
            if (k == 0) k = Integer.compare(row, other.row);
            return k != 0 ? k : id.compareTo(other.id);
        }
    }
    record Row(String role, int ordinal, TreeMap<String,String[]> items) {}
    record Summary(int records, String ids, long links, String index) {}
    record Snapshot(Summary summary, Map<String,Integer> recipes, TreeMap<Item,String[]> entries,
                    List<String> rowOrder) {}

    private static void require(boolean ok, String message) throws IOException {
        if (!ok) throw new IOException(message);
    }
    private static String id(DataInputStream in) throws IOException {
        String key = in.readUTF();
        require(ID.matcher(key).matches(), "Bad resource ID");
        return key;
    }
    private static void put(MessageDigest sha, String value) {
        sha.update(value.getBytes(StandardCharsets.UTF_8));
        sha.update((byte) 0);
    }

    static Snapshot read(InputStream source) throws IOException, NoSuchAlgorithmException {
        var recipeHash = MessageDigest.getInstance("SHA-256");
        var indexHash = MessageDigest.getInstance("SHA-256");
        var bucketHash = MessageDigest.getInstance("SHA-256");
        var recipes = new TreeMap<String,Integer>();
        var dictionary = new ArrayList<String>();
        var known = new HashSet<String>();
        var totals = new HashMap<String,Integer>();
        var rows = new ArrayList<Row>();
        int records = 0;
        long links = 0;
        try (var in = new DataInputStream(new BufferedInputStream(source, 65536))) {
            require(in.readInt() == CraftingTrace.MAGIC, "Missing FDJ1 header");
            for (;;) {
                int tag = in.readUnsignedByte();
                if (tag == 0) break;
                switch (tag) {
                    case 1 -> {
                        int n = in.readInt();
                        require(rows.isEmpty() && n >= 0 && n <= MAX_IDS - records, "Invalid recipe list");
                        records += n;
                        String prev = "";
                        for (int i = 0; i < n; i++) {
                            String s = id(in);
                            require(prev.compareTo(s) <= 0, "Recipe IDs out of order");
                            prev = s;
                            if (known.add(s)) dictionary.add(s);
                            recipes.merge(s, 1, Integer::sum);
                            put(recipeHash, s);
                        }
                    }
                    case 2 -> {
                        String role = in.readUTF();
                        require(ROLE.matcher(role).matches() && rows.size() < 64, "Bad role");
                        rows.add(new Row(role, totals.merge(role, 1, Integer::sum), new TreeMap<>()));
                    }
                    case 3 -> {
                        require(!rows.isEmpty(), "Missing row");
                        String item = id(in);
                        int n = in.readInt();
                        require(n > 0 && n <= MAX_LINKS - links, "Invalid link count");
                        links += n;
                        var sorted = new String[n];
                        for (int i = 0; i < n; i++) {
                            int index = in.readInt();
                            if (index == -1) {
                                String s = id(in);
                                require(known.add(s) && dictionary.size() < MAX_IDS, "Invalid dictionary update");
                                index = dictionary.size();
                                dictionary.add(s);
                            }
                            require(index >= 0 && index < dictionary.size(), "Unknown recipe code");
                            sorted[i] = dictionary.get(index);
                            require(i == 0 || sorted[i-1].compareTo(sorted[i]) <= 0, "Unsorted recipe links");
                        }
                        require(rows.getLast().items.put(item, sorted) == null, "Duplicate item inside one row");
                    }
                    default -> throw new IOException("Unknown FDJ1 record");
                }
            }
            require(in.read() == -1 && records > 0 && links > 0, "Trailing data or empty JEI capture");
        }
        var entries = new TreeMap<Item,String[]>();
        for (Row row : rows) {
            for (var e : row.items.entrySet()) {
                put(indexHash, row.role);
                put(indexHash, e.getKey());
                for (String recipe : e.getValue()) put(bucketHash, recipe);
                indexHash.update(bucketHash.digest());
                entries.put(new Item(row.role, row.ordinal, e.getKey()), e.getValue());
            }
        }
        var summary = new Summary(records, HEX.formatHex(recipeHash.digest()), links, HEX.formatHex(indexHash.digest()));
        return new Snapshot(summary, recipes, entries, rows.stream().map(Row::role).toList());
    }

    static void verify(Snapshot data, String inventory) throws IOException {
        var fields = new HashMap<String,String>();
        for (String s : inventory.split(" ")) {
            if (!s.startsWith("crafting")) continue;
            int split = s.indexOf('=');
            require(split > 0 && fields.put(s.substring(0, split), s.substring(split + 1)) == null,
                    "Invalid inventory field");
        }
        Summary q = data.summary;
        require(Integer.toString(q.records).equals(fields.get("craftingRecipes"))
                && q.ids.equals(fields.get("craftingIds"))
                && Long.toString(q.links).equals(fields.get("craftingLinks"))
                && q.index.equals(fields.get("craftingIndex")), "Capture differs from original probe");
    }

    private static Snapshot load(Path trial, Map<String,String> pins) throws Exception {
        require(Files.isRegularFile(trial.resolve("complete")), "Missing completed trial");
        var m = new Properties();
        try (var in = Files.newBufferedReader(trial.resolve("manifest.txt"))) { m.load(in); }
        require("0".equals(m.getProperty("exit_code")) && "True".equals(m.getProperty("world"))
                && "FDJ1".equals(m.getProperty("crafting_trace")), "Not a successful FDJ1 world diagnostic");
        for (String name : List.of("level_sha256", "probe_sha256", "java_sha256")) {
            String hash = m.getProperty(name);
            require(hash != null && hash.matches("[A-Fa-f0-9]{64}")
                    && pins.computeIfAbsent(name, k -> hash).equals(hash), "Different save, probe or JVM");
        }
        String inventory = null;
        boolean done = false;
        for (String line : Files.readAllLines(trial.resolve("probe.txt"))) {
            if (line.matches("\\d+ done")) done = true;
            require(!line.matches("\\d+ (inventory_error|failed) .*"), "Client probe failure");
            if (!line.matches("\\d+ inventory .*")) continue;
            require(done && inventory == null, "Inventory missing timing boundary or duplicated");
            inventory = line;
        }
        require(inventory != null, "Missing inventory");
        var data = read(Files.newInputStream(trial.resolve("crafting-links.fdj")));
        verify(data, inventory);
        return data;
    }

    static final class Counts {
        long pairs, removed, added;
        void add(int delta) {
            pairs++;
            if (delta < 0) removed -= delta;
            else added += delta;
        }
        @Override public String toString() { return pairs + "," + removed + "," + added; }
    }
    record Diff(Counts records, Counts links, SortedMap<String,Counts> idGroups, SortedMap<String,Counts> groups) {}
    private static String ns(String s) { return s.substring(0, s.indexOf(':')); }
    private static final String[] EMPTY = {};

    static Diff compare(Snapshot a, Snapshot b, Writer ids, Writer links) throws IOException {
        var diff = new Diff(new Counts(), new Counts(), new TreeMap<>(), new TreeMap<>());
        ids.write("recipe\treference_count\tcandidate_count\n");
        var recipes = new TreeSet<>(a.recipes.keySet());
        recipes.addAll(b.recipes.keySet());
        for (String id : recipes) {
            int x = a.recipes.getOrDefault(id, 0), y = b.recipes.getOrDefault(id, 0);
            if (x == y) continue;
            ids.write(id + "\t" + x + "\t" + y + "\n");
            diff.records.add(y - x);
            diff.idGroups.computeIfAbsent(ns(id), k -> new Counts()).add(y - x);
        }

        links.write("role\trow\titem\trecipe\treference_count\tcandidate_count\n");
        var items = new TreeSet<>(a.entries.keySet());
        items.addAll(b.entries.keySet());
        for (Item item : items) {
            String[] x = a.entries.getOrDefault(item, EMPTY), y = b.entries.getOrDefault(item, EMPTY);
            int i = 0, j = 0;
            while (i < x.length || j < y.length) {
                String recipe = j == y.length || (i < x.length && x[i].compareTo(y[j]) <= 0) ? x[i] : y[j];
                int start = i, other = j;
                while (i < x.length && x[i].equals(recipe)) i++;
                while (j < y.length && y[j].equals(recipe)) j++;
                int nx = i - start, ny = j - other;
                if (nx == ny) continue;
                links.write(item.role + "\t" + item.row + "\t" + item.id + "\t" + recipe + "\t" + nx + "\t" + ny + "\n");
                String group = item.role + "," + item.row + "," + ns(item.id) + "," + ns(recipe);
                diff.groups.computeIfAbsent(group, k -> new Counts()).add(ny - nx);
                diff.links.add(ny - nx);
            }
        }
        require(diff.links.added - diff.links.removed == b.summary.links - a.summary.links
                && diff.records.added - diff.records.removed == b.summary.records - a.summary.records,
                "Unbalanced comparison");
        return diff;
    }

    private static void groups(Path file, String header, SortedMap<String,Counts> groups) throws IOException {
        try (var csv = Files.newBufferedWriter(file, StandardOpenOption.CREATE_NEW)) {
            csv.write(header + ",changed_keys,removed,added\n");
            for (var e : groups.entrySet()) csv.write(e.getKey() + "," + e.getValue() + "\n");
        }
    }

    // Compare each complete second launch against a fixed participant.
    // Only counts and hashes go to the shared report, never the FDJ1 files.
    private static void survey(Path root, Path report) throws Exception {
        var pins = new HashMap<String,String>();
        var keys = new LinkedHashSet<String>();
        var table = Files.readAllLines(report.resolve("recipe-ids.csv"));
        require(!table.isEmpty() && table.getFirst().equals(
                "block,version,count,sawmill,other,all_sha256,other_sha256"), "Bad recipe table");
        for(int i=1; i<table.size(); i++) {
            var cols = table.get(i).split(",", -1);
            require(cols.length==7 && cols[0].matches("[1-9][0-9]?")
                    && cols[1].matches("none|0[.]1[.][0-9]+")
                    && keys.add(cols[0]+"-"+cols[1]), "Invalid participant");
        }
        require(!keys.isEmpty(), "Missing participants");
        String reference = keys.contains("1-none") ? "1-none" : keys.getFirst();
        Snapshot original = load(root.resolve(reference).resolve("trials/2"), pins);
        var rows = new ArrayList<String>();
        rows.add("block,version,reference,recipes,recipe_digest,links,index_digest,row_order_equal,"
                +"changed_recipes,removed_recipes,added_recipes,changed_keys,removed_links,added_links");
        var distinct = new HashSet<Summary>();
        int differing=0, orderMismatch=0;
        long maxChangedKeys=0;
        for (String key : keys) {
            var trial = root.resolve(key).resolve("trials/2");
            var manifest = new Properties();
            try (var in = Files.newBufferedReader(trial.resolve("manifest.txt"))) { manifest.load(in); }
            String[] arm=key.split("-");
            require(arm[1].equals(manifest.getProperty("version")) && "2".equals(manifest.getProperty("round"))
                    && "True".equals(manifest.getProperty("after_gc")), "Wrong crafting participant");
            var actual = reference.equals(key) ? original : load(trial,pins);
            Summary s=actual.summary;
            distinct.add(s);
            var diff = compare(original,actual,Writer.nullWriter(),Writer.nullWriter());
            boolean sameOrder=original.rowOrder.equals(actual.rowOrder);
            if(!sameOrder)orderMismatch++;
            if(!sameOrder || !original.summary.equals(s) || diff.records.pairs>0 || diff.links.pairs>0)differing++;
            maxChangedKeys=Math.max(maxChangedKeys,diff.links.pairs);
            rows.add(arm[0]+","+arm[1]+","+reference+","+s.records+","+s.ids+","+s.links+","+s.index+","
                    +sameOrder+","+diff.records+","+diff.links);
        }
        Files.write(report.resolve("crafting-checks.csv"),rows);
        System.out.println("Crafting trace digests checked for "+keys.size()+" sessions, reference="+reference
                +" distinct_summaries="+distinct.size()+" differing_sessions="+differing
                +" max_changed_keys="+maxChangedKeys+" row_order_mismatch="+orderMismatch);
    }

    public static void main(String[] args) throws Exception {
        if (args.length==3 && args[0].equals("--survey")) {
            survey(Path.of(args[1]),Path.of(args[2]));
            return;
        }
        if (args.length != 3) throw new IllegalArgumentException("reference-trial candidate-trial new-local-directory");
        var pins = new HashMap<String,String>();
        Snapshot a = load(Path.of(args[0]), pins);
        Snapshot b = load(Path.of(args[1]), pins);
        Path dir = Files.createDirectory(Path.of(args[2]));
        Diff d;
        try (var ids = Files.newBufferedWriter(dir.resolve("recipe-changes.tsv"), StandardOpenOption.CREATE_NEW);
             var links = Files.newBufferedWriter(dir.resolve("link-changes.tsv"), StandardOpenOption.CREATE_NEW)) {
            d = compare(a, b, ids, links);
        }
        groups(dir.resolve("recipe-namespaces.csv"), "recipe_namespace", d.idGroups);
        groups(dir.resolve("link-namespaces.csv"), "role,row,item_namespace,recipe_namespace", d.groups);
        String summary = "reference " + a.summary + "\ncandidate " + b.summary
                + "\nrow_order_equal=" + a.rowOrder.equals(b.rowOrder)
                + "\nchanged_keys,removed,added\nrecipes=" + d.records + "\nlinks=" + d.links + "\n";
        Files.writeString(dir.resolve("summary.txt"), summary, StandardOpenOption.CREATE_NEW);
        System.out.print(summary);
    }
}

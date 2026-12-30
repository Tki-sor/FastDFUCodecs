import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Offline check of the saved overworld in completed, marked ATM10 copies.
 * Only reads metadata, the location table and the template's level.dat.
 * Output contains no filenames, coordinates, player data or world paths.
 * Occupancy is a coarse regression check, not a chunk content comparison.
 * Java 21+: java AtmRegionFiles.java <survey-root> <report-dir> <template>
 * For a single pilot: java AtmRegionFiles.java --pilot <copy> <template>
 */
final class AtmRegionFiles {
    private static final Pattern REGION = Pattern.compile("r\\.-?[0-9]+\\.-?[0-9]+\\.mca");
    private static final String HEADER = "initial_files,initial_zero,initial_slots,files,zero,nonzero,bytes," +
            "new_zero,new_nonzero,missing_files,emptied_files,slots,new_slots,missing_slots";

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
    private static Path directory(Path dir, String... children) throws IOException {
        require(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), "Expected an ordinary directory");
        for (String child : children) {
            dir = dir.resolve(child);
            require(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), "Missing or linked subdirectory");
        }
        require(dir.toAbsolutePath().normalize().equals(dir.toRealPath()), "Linked directory");
        return dir;
    }
    private static Path file(Path dir, String name) {
        Path p=dir.resolve(name);
        require(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS), "Missing or linked file");
        return p;
    }
    private static Path world(Path copy) throws IOException {
        directory(copy);
        require(Files.readString(file(copy,".fastdfu-test")).strip().equals("fastdfu benchmark"),
                "Expected a benchmark copy");
        return directory(copy, "saves", "benchmark");
    }
    private static String digest(Path path) throws IOException, NoSuchAlgorithmException {
        var sha=MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(path), sha)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().withUpperCase().formatHex(sha.digest());
    }
    private static BitSet locations(long bytes, byte[] table) {
        require(bytes>=8192 && bytes%4096==0 && table.length==4096, "Incomplete Anvil region");
        var buffer=ByteBuffer.wrap(table);
        var slots=new BitSet(1024);
        for (int i=0;i<1024;i++) {
            int loc=buffer.getInt();
            if (loc==0) continue;
            int start=loc>>>8, length=loc&255;
            require(start>=2 && length>0 && start+length<=bytes/4096, "Invalid Anvil location");
            slots.set(i);
        }
        return slots;
    }
    private static final class Snapshot extends SimpleFileVisitor<Path> {
        final Set<String> names=new HashSet<>();
        final Map<String,BitSet> regions=new HashMap<>();
        long bytes;
        int slots;
        int empty() { return names.size()-regions.size(); }
        void add(String key, long size, BitSet data) {
            require(names.add(key),"Duplicate region");
            if (size==0) return;
            regions.put(key,data);
            slots+=data.cardinality();
            bytes+=size;
        }
        @Override public FileVisitResult visitFile(Path path, BasicFileAttributes a) throws IOException {
            String name=path.getFileName().toString();
            if (REGION.matcher(name).matches()) {
                require(a.isRegularFile() && !a.isSymbolicLink(), "Linked or non-regular region");
                BitSet data=null;
                if (a.size()>0) {
                    try (var stream=Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                        data=locations(a.size(),stream.readNBytes(4096));
                    }
                }
                add(name,a.size(),data);
            }
            return FileVisitResult.CONTINUE;
        }
        static Snapshot read(Path world) throws IOException {
            var snapshot=new Snapshot();
            Files.walkFileTree(directory(world,"region"),Set.of(),1,snapshot);
            return snapshot;
        }
        String against(Snapshot initial) {
            int newZero=0,newNonzero=0,missing=0,emptied=0,kept=0;
            for (String name:names) if (!initial.names.contains(name)) {
                if (regions.containsKey(name)) newNonzero++;
                else newZero++;
            }
            for (String name:initial.names) {
                if (!names.contains(name)) missing++;
                else if (!regions.containsKey(name) && initial.regions.containsKey(name)) emptied++;
                if (regions.containsKey(name) && initial.regions.containsKey(name)) {
                    var overlap=(BitSet)regions.get(name).clone();
                    overlap.and(initial.regions.get(name));
                    kept+=overlap.cardinality();
                }
            }
            return initial.names.size()+","+initial.empty()+","+initial.slots+","+names.size()+","+
                    empty()+","+regions.size()+","+bytes+","+newZero+","+newNonzero+","+missing+","+
                    emptied+","+slots+","+(slots-kept)+","+(initial.slots-kept);
        }
    }
    private static List<String> csv(String line) {
        var fields = new ArrayList<String>();
        int at = 0;
        for (;;) {
            var value = new StringBuilder();
            if (at < line.length() && line.charAt(at) == '"') {
                at++;
                for (;;) {
                    require(at < line.length(), "Unclosed CSV quote");
                    char c = line.charAt(at++);
                    if (c != '"') { value.append(c); continue; }
                    if (at == line.length() || line.charAt(at) != '"') break;
                    value.append('"');
                    at++;
                }
            } else {
                while (at < line.length() && line.charAt(at) != ',') {
                    char c = line.charAt(at++);
                    require(c != '"', "Unexpected CSV quote");
                    value.append(c);
                }
            }
            fields.add(value.toString());
            if (at == line.length()) return fields;
            require(line.charAt(at++) == ',', "Unexpected character after CSV field");
        }
    }
    private static String inspect(Path copy, String round, String version, String sha, Snapshot initial)
            throws IOException {
        Path save=world(copy);
        Path trial=directory(copy,"trials",round);
        require(Files.readString(file(trial,"complete")).strip().equals("complete"),"Incomplete run");
        var lines=Files.readAllLines(file(trial,"manifest.txt"));
        for (String tag:List.of("round="+round, "world=True", "level_sha256="+sha, "exit_code=0")) {
            require(lines.contains(tag),"Different template or failed run");
        }
        if (version!=null) require(lines.contains("version="+version),"Different version");
        return Snapshot.read(save).against(initial);
    }
    private static void audit(Path root, Path out, Snapshot initial, String sha) throws IOException {
        directory(root);
        directory(out);
        var trials=Files.readAllLines(file(out,"trials.csv"));
        var columns=csv(trials.getFirst().replaceFirst("^\uFEFF",""));
        require(new HashSet<>(columns).size()==columns.size() && columns.containsAll(
                List.of("block","round","version","level_sha256","entered_ms","reload_server_ms")),
                "Unexpected trial header");
        var rows=new ArrayList<String>();
        rows.add("block,round,version,"+HEADER);
        Set<String> seen=new HashSet<>();
        for (int i=1;i<trials.size();i++) {
            var fields=csv(trials.get(i));
            require(fields.size()==columns.size(),"Bad row");
            String block=fields.get(columns.indexOf("block")),round=fields.get(columns.indexOf("round")),
                    version=fields.get(columns.indexOf("version")),key=String.join(",",block,round,version);
            require(block.matches("[1-9][0-9]?") && round.matches("[12]") &&
                    version.matches("none|0[.]1[.][0-9]{1,2}") && seen.add(key),"Invalid trial identity");
            boolean entry=!fields.get(columns.indexOf("entered_ms")).isEmpty();
            require(entry == !fields.get(columns.indexOf("reload_server_ms")).isEmpty() &&
                    entry == round.equals("2"),"Expected a two-round world survey");
            if (!entry) continue;
            require(sha.equals(fields.get(columns.indexOf("level_sha256"))),"Wrong template");
            rows.add(key+","+inspect(root.resolve(block+"-"+version),round,version,sha,initial));
        }
        require(rows.size()>1 && seen.size()==2*(rows.size()-1),"Unpaired trials");
        for (String key:seen) {
            var parts=key.split(",");
            require(seen.contains(parts[0]+",1,"+parts[2]),"Missing first launch");
        }
        var tmp=Files.createTempFile(out,"region-files-",".tmp");
        try {
            Files.write(tmp,rows,StandardCharsets.UTF_8);
            Files.move(tmp,out.resolve("region-files.csv"),StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
        System.out.println("Overworld snapshots checked: "+(rows.size()-1));
    }
    private static void check() {
        Snapshot before=new Snapshot(), after=new Snapshot();
        var table=new byte[4096];
        ByteBuffer.wrap(table).putInt(0,513).putInt(4092,769);
        BitSet data=locations(16384,table);
        require(data.cardinality()==2 && data.get(0) && data.get(1023),
                "Header endianness or slot numbering");
        before.add("a",16384,data); before.add("b",16384,data); before.add("c",0,null);
        after.add("a",12288,BitSet.valueOf(new long[]{3})); after.add("b",0,null);
        after.add("d",0,null); after.add("e",16384,data);
        require(after.against(before).equals("3,1,4,4,2,2,28672,1,1,1,1,4,3,3"),"Occupancy difference");
        boolean failed=false;
        try { locations(12288,table); } catch (IllegalArgumentException invalid) { failed=true; }
        require(failed,"Out-of-file slot accepted");
    }
    public static void main(String[] args) throws Exception {
        check();
        if (args.length==0) { System.out.println("Region file checks passed"); return; }
        require(args.length==3,"Supply survey root, report, template or --pilot, copy, template");
        Path save=world(Path.of(args[2]));
        String sha=digest(file(save,"level.dat"));
        Snapshot initial=Snapshot.read(save);
        if (args[0].equals("--pilot")) {
            System.out.println(HEADER);
            System.out.println(inspect(Path.of(args[1]),"1",null,sha,initial));
        } else audit(Path.of(args[0]),Path.of(args[1]),initial,sha);
    }
}

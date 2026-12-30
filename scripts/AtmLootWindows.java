import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Offline audit for paired ATM10 trials. Java 21+, no dependencies.
 * Run with no arguments for checks or with <survey-root> <report-directory>.
 * Phase lengths are the probe's monotonic-clock durations from trials.csv.
 * JEIStuff reports its own elapsed milliseconds. Use the log clock only to
 * check containment. With a missing, duplicate or crossing scan, report its
 * count and leave duration, tables and recipes empty. Keep the entire phase.
 * Watchdog columns count dumps, at most one hit per category per dump.
 * Dumps are sparse, threshold-triggered and may overlap categories. They
 * cannot measure total wait time or identify the cause of a slow phase.
 */
final class AtmLootWindows {
    private static final Pattern HEADER = Pattern.compile(
            "^\\[[^\\]]{0,64}?(\\d\\d):(\\d\\d):(\\d\\d)[.,](\\d{3})\\]\\s+" +
            "\\[([^\\]]+)/[A-Z]+\\] \\[([^\\]/]+)(?:/[^\\]]*)?\\]:\\s*");
    private static final Pattern MARKER = Pattern.compile(
            "FastDfuTest [0-9]+ (open|ready|reload_request|reload_server)(?: |$)");
    private static final Pattern TIME = Pattern.compile("\\bms=([0-9]+(?:[.][0-9]+)?)(?: |$)");
    private static final Pattern SCAN = Pattern.compile(
            "JEIStuff walked (\\d+) loot tables in (\\d+)ms producing (\\d+) recipes\\s*");
    private static final String WATCHDOG = "org.embeddedt.modernfix.world.IntegratedWatchdog";
    private static final String HEADER_CSV = "block,round,version,phase,phase_ms,scans,contained," +
            "loot_ms,tables,recipes,dumps,server_stacks,server_wait,server_index,server_map_wait," +
            "server_map_gated,server_map_hooks,async_locator_wait,scan_eviction_force,map_with_force";

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
    private static long between(long from, long to) {
        return Math.floorMod(to - from, 86_400_000L);
    }
    private static int value(Matcher m, int i) {
        return Integer.parseInt(m.group(i));
    }
    private static final class Dump {
        boolean server, wait, index, map, gated, hooks, async, force;
        boolean inThread, main, waiting, loot, exploration, storage, locating, direct, common, locator;
        boolean forced, close, getRegion, scan;
        void commitThread() {
            if (!inThread) return;
            if (main) {
                server = true;
                wait |= waiting;
                if (waiting && loot && exploration && storage && locating) {
                    map = true;
                    gated |= direct;
                    hooks |= common;
                }
            }
            async |= waiting && locator && storage;
            force |= forced && close && getRegion && scan;
            inThread = false;
        }
        void accept(String line) {
            if (line.startsWith("\"")) {
                commitThread();
                main = line.startsWith("\"Server thread\" ");
                waiting = line.contains(" WAITING") || line.contains(" TIMED_WAITING");
                loot = exploration = storage = locating = direct = common = locator = false;
                forced = close = getRegion = scan = false;
                inThread = true;
            } else if (inThread && line.stripLeading().startsWith("at ")) {
                // A locked synchronizers section may insert blank lines before
                // ModernFix's extended trace. Only the next thread or log header
                // ends this stack. Never split a single thread at a blank line.
                storage |= line.contains(".StructureCheck.tryLoadFromStorage(");
                locator |= line.contains(".repurposedstructures.utils.AsyncLocator.");
                forced |= line.contains(".FileDispatcherImpl.force0(") || line.contains(".FileChannelImpl.force(");
                close |= line.contains(".RegionFile.close(");
                getRegion |= line.contains(".RegionFileStorage.getRegionFile(");
                scan |= line.contains(".RegionFileStorage.scanChunk(");
                if (main) {
                    index |= line.contains(".fettle.recipe.RecipeIndex.build(");
                    loot |= line.contains(".jeistuff.recipe.LootRecipes.applyLootModifiers(");
                    exploration |= line.contains(".ExplorationMapFunction.run(");
                    locating |= line.contains(".findNearestMapStructure(");
                    direct |= line.contains(".jeistuff.recipe.LootRecipes.addGatedModifiers(");
                    common |= line.contains(".CommonHooks.modifyLoot(");
                }
            }
        }
    }
    private static final class Phase {
        final String name;
        final long start;
        final String length;
        int scans, tables, recipes;
        long lootMs, scanEnd;
        boolean contained;
        final int[] counters = new int[10];
        Phase(String name, long start, String length) {
            require(length.matches("[0-9]{1,8}(?:[.][0-9]{1,6})?"), "Invalid trial timing");
            this.name = name;
            this.start = start;
            this.length = length;
        }
        void dump(Dump d) {
            d.commitThread();
            int i=0;
            for (boolean hit : new boolean[]{true,d.server,d.wait,d.index,d.map,d.gated,
                    d.hooks,d.async,d.force,d.map && d.force}) {
                if (hit) counters[i]++;
                i++;
            }
        }
        void scan(Matcher m, long when) {
            scans++;
            scanEnd = between(start,when);
            tables = value(m,1);
            lootMs = value(m,2);
            recipes = value(m,3);
        }
        void close(String message, long end) {
            var m = TIME.matcher(message);
            double duration = Double.parseDouble(length);
            require(m.find() && Math.abs(Double.parseDouble(m.group(1)) - duration) < .001,
                    "Probe time differs from trial table");
            long wallTime = between(start,end);
            // Compare both with the logged request and with the measured duration
            // counted back from completion. Exclude a walk that starts in the queue.
            // Large boundary discrepancies are also reported without a duration.
            contained = scans == 1 && Math.abs(wallTime-duration) <= 1000 &&
                    scanEnd >= lootMs && scanEnd <= wallTime && wallTime-scanEnd+lootMs <= duration;
        }
        String row(String key) {
            StringBuilder row = new StringBuilder(key).append(',').append(name).append(',')
                    .append(length).append(',').append(scans);
            if (contained) row.append(",1,").append(lootMs).append(',').append(tables).append(',').append(recipes);
            else row.append(",0,,,");
            for (int n : counters) row.append(',').append(n);
            return row.toString();
        }
    }

    private static List<Phase> inspect(BufferedReader reader, String entry, String reload) throws IOException {
        var phases = new ArrayList<Phase>();
        String[] expected = {"open","ready","reload_request","reload_server"};
        int at=0;
        Phase phase=null;
        Dump dump=null;
        for (String line; (line=reader.readLine())!=null;) {
            var h = HEADER.matcher(line);
            if (!h.lookingAt()) {
                if (dump!=null) dump.accept(line);
                continue;
            }
            if (dump!=null) {
                phase.dump(dump);
                dump=null;
            }
            String logger = h.group(6);
            if (!logger.equals("STDOUT") && !logger.equals(WATCHDOG)
                    && !logger.equals("cy.jdkdigital.jeistuff.JeiStuff")) continue;
            String text = line.substring(h.end());
            long when = ((value(h,1)*60L + value(h,2))*60L + value(h,3))*1000L + value(h,4);
            String thread = h.group(5);
            if (logger.equals("STDOUT")) {
                var m = MARKER.matcher(text);
                if (!m.find()) continue;
                require(at<4 && m.group(1).equals(expected[at]), "Unexpected phase order");
                require(thread.equals(at==3 ? "Server thread" : "Render thread"), "Unexpected probe thread");
                if (at==0 || at==2) {
                    phase = new Phase(at==0 ? "entry" : "reload_server",when,at==0 ? entry : reload);
                    phases.add(phase);
                } else {
                    phase.close(text,when);
                    phase=null;
                }
                at++;
            } else if (phase!=null) {
                if (logger.equals(WATCHDOG) && text.equals("Thread Dump:")) {
                    dump = new Dump();
                } else if (thread.equals("Server thread") && logger.equals("cy.jdkdigital.jeistuff.JeiStuff")) {
                    var m = SCAN.matcher(text);
                    if (m.matches()) phase.scan(m,when);
                }
            }
        }
        require(at==4, "Incomplete entry or server reload");
        return phases;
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

    private static void survey(Path root, Path out) throws IOException {
        var source = Files.readAllLines(out.resolve("trials.csv"),StandardCharsets.UTF_8);
        require(source.size()>1,"Missing trial data");
        var columns = csv(source.getFirst().replaceFirst("^\uFEFF",""));
        require(new HashSet<>(columns).size()==columns.size() &&
                columns.containsAll(List.of("block","round","version","entered_ms","reload_server_ms")),
                "Duplicate or missing column");
        var seen = new HashSet<String>();
        var result = new ArrayList<String>();
        result.add(HEADER_CSV);
        int valid=0;
        for (int i=1; i<source.size(); i++) {
            var fields=csv(source.get(i));
            require(fields.size()==columns.size(), "Invalid trial row");
            String block=fields.get(columns.indexOf("block")), round=fields.get(columns.indexOf("round")),
                    version=fields.get(columns.indexOf("version")), entry=fields.get(columns.indexOf("entered_ms")),
                    reload=fields.get(columns.indexOf("reload_server_ms"));
            String key = String.join(",",block,round,version);
            require(block.matches("[1-9][0-9]?") && round.matches("[12]") &&
                    version.matches("none|opcodes|prefixes|0[.]1[.][0-9]{1,2}") && seen.add(key),
                    "Invalid or duplicate trial identity");
            if (entry.isEmpty() && reload.isEmpty()) continue;
            require(round.equals("2") && !entry.isEmpty() && !reload.isEmpty(), "Invalid world row");
            Path log=root.resolve(block+"-"+version).resolve("trials/2/latest.log");
            require(Files.isRegularFile(log,LinkOption.NOFOLLOW_LINKS),"Missing log");
            try (var reader=Files.newBufferedReader(log,StandardCharsets.UTF_8)) {
                for (Phase phase : inspect(reader,entry,reload)) {
                    result.add(phase.row(key));
                    if (phase.contained) valid++;
                }
            }
        }
        require(result.size()>1, "No world trial");
        Path target = out.resolve("loot-windows.csv");
        Path tmp=Files.createTempFile(out,"loot-windows-",".tmp");
        try {
            Files.write(tmp,result,StandardCharsets.UTF_8);
            try {
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp,target,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        System.out.printf(Locale.ROOT,"Loot audit: %d/%d single scans within phase%n",valid,result.size()-1);
    }
    private static void check() throws IOException {
        String client = " [Render thread/INFO] [STDOUT/]: FastDfuTest 1 ";
        String scan = " [Server thread/INFO] [cy.jdkdigital.jeistuff.JeiStuff/]: " +
                "JEIStuff walked 5 loot tables in 900ms producing 4 recipes\n";
        String text = "[test 23:59:59.500]" + client + "open\n[test 00:00:00.500]" + scan +
                "[test 00:00:00.700]" + client + "ready ms=1200.000\n" +
                "[test 00:00:02.000]" + client + "reload_request round=1\n" +
                "[test 00:00:02.500]" + scan +
                "[test 00:00:02.700] [test/WARN] [" + WATCHDOG + "/]: Thread Dump:\n" +
                "\"Server thread\" Id=1 WAITING\n at a.jeistuff.recipe.LootRecipes.applyLootModifiers(X)\n" +
                " at a.ExplorationMapFunction.run(X)\n at a.StructureCheck.tryLoadFromStorage(X)\n" +
                " at a.ServerLevel.findNearestMapStructure(X)\n at a.CommonHooks.modifyLoot(X)\n" +
                "\"IO\" Id=2 RUNNABLE\n at a.FileDispatcherImpl.force0(X)\n at a.RegionFile.close(X)\n" +
                " at a.RegionFileStorage.getRegionFile(X)\n at a.RegionFileStorage.scanChunk(X)\n" +
                "[test 00:00:03.500] [Server thread/INFO] [STDOUT/]: FastDfuTest 2 reload_server round=1 ms=1500.000\n";
        var phases = inspect(new BufferedReader(new StringReader(text)),"1200.000","1500");
        var a=phases.getFirst();
        var b=phases.getLast();
        require(a.contained && a.lootMs==900 && !b.contained && b.scans==1, "Clock or containment");
        require(Arrays.equals(b.counters,new int[]{1,1,1,0,1,0,1,0,1,1}), "Stack category");
        require(csv(b.row("1,2,none")).size()==csv(HEADER_CSV).size(), "Missing cells");
        String queued=text.replace("ready ms=1200.000","ready ms=950");
        var queueTest=inspect(new BufferedReader(new StringReader(queued)),"950","1500");
        require(!queueTest.getFirst().contained, "Scan begins before measured time");
        var repeated=inspect(new BufferedReader(new StringReader(text.replace(scan,
                scan+"[test 00:00:00.510]"+scan))),"1200","1500");
        require(!repeated.getFirst().contained && repeated.getFirst().scans==2, "Repeated walk");
        var missing=inspect(new BufferedReader(new StringReader(text.replace("JEIStuff walked","other"))),
                "1200","1500");
        require(!missing.getFirst().contained && missing.getFirst().scans==0, "Missing walk");
        Dump d=new Dump();
        for (String s : List.of("\"IO\" Id=1 RUNNABLE"," at a.FileChannelImpl.force(X)",
                "\"IO\" Id=2 WAITING"," at a.RegionFile.close(X)"," at a.RegionFileStorage.getRegionFile(X)",
                " at a.RegionFileStorage.scanChunk(X)")) d.accept(s);
        d.commitThread();
        require(!d.force,"Mixed unrelated threads");
        Dump extended = new Dump();
        for (String s : List.of("\"worker\" Id=3 WAITING", " at a.StructureCheck.tryLoadFromStorage(X)",
                " ...", "", " Number of locked synchronizers = 1", "", "extended trace:",
                " at a.repurposedstructures.utils.AsyncLocator.doLocateLevel(X)")) extended.accept(s);
        extended.commitThread();
        require(extended.async,"Extended trace lost its waiting frame");
        System.out.println("Loot window checks passed");
    }
    public static void main(String[] args) throws IOException {
        check();
        if (args.length==2) survey(Path.of(args[0]),Path.of(args[1]));
        else if (args.length!=0) throw new IllegalArgumentException("Supply survey root and report directory");
    }
}

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Offline, Java 21+. Run "java AtmSurveyIssues.java" for the in-memory checks
 * or append <survey-root> <report-directory> to audit all rows of trials.csv.
 * Only validated block, round, version and fixed numeric columns leave memory.
 *
 * Counts cover the entire log, including startup and shutdown. One log record
 * starts at the timestamped level header and includes its following stack.
 * A marker such as [BlockableEventLoop/FATAL] is independent of log level.
 * The same exception can appear in two records and in multiple lines of each.
 * Count affected affix sync windows separately. Do not infer a number of
 * distinct exceptions from line or record counts.
 *
 * sync_issue = sync_fault OR sync_incomplete OR affix_mismatch.
 * sync_fault covers a network registry deserialization failure, another
 * Placebo dynamic-registry error, a failing reload payload, an empty:empty
 * exception associated with a client task or a sync, or a client task error
 * on the syncing thread during the affix window. A later "Completed sync"
 * or matching registration counts cannot erase evidence of a failure.
 * sync_incomplete covers unpaired markers, missing registration within an
 * affix window or missing expected world evidence. A world run expects a
 * complete render-thread sync on entry and on reload plus a server count.
 * affix_mismatch compares the last render/server counts when both are known.
 * -1 means an absent last count. A menu-only JVM needs no sync evidence.
 *
 * entry: open through ready. reload: reload_request through reload_client.
 * other: startup, idle gaps or shutdown. Flags apply to individual JVMs.
 * For sensitivity analysis, omit a whole paired block if either relevant
 * participant was flagged. Keep the original complete series alongside it.
 */
final class AtmSurveyIssues {
    // The prefix preceding the clock may be e.g. 2712月2026. No calendar parsing.
    private static final String STAMP = "^\\[[^\\]]{0,64}\\d\\d:\\d\\d:\\d\\d(?:[.,]\\d{1,9})?\\]\\s+";
    private static final Pattern HEADER = Pattern.compile(STAMP +
            "\\[([^\\]]+)/([A-Z]+)\\]\\s+\\[([^\\]/]+)(?:/([^\\]]*))?\\]:\\s*");
    private static final Pattern LOST = Pattern.compile(STAMP + "\\[[^\\]]+/(?:ERROR|FATAL)\\]");
    private static final Pattern PROBE = Pattern.compile(
            "FastDfuTest [0-9]+ (menu|menu_only|open|ready|reload_request|reload_client|done)(?: |$)");
    private static final Pattern REGISTER = Pattern.compile("^Registered ([0-9]+) affixes?\\.?\\s*$");
    private static final Pattern OVERLAP = Pattern.compile(
            "Overlapping Mixin target com\\.mojang\\.serialization\\.codecs\\.RecordCodecBuilder(?:\\s|$)");
    private static final String NETWORK = "Failure when deserializing a dynamic registry object via network:";
    private static final Pattern AFFIX_FAILURE = Pattern.compile(
            "^" + NETWORK + "\\s*Registry:\\s*affixes(?:,|\\s|$)");
    private static final String EMPTY = "unbound value: empty:empty";
    private static final String PAYLOAD = "placebo:reload_sync_content";
    private static final String JEI = "mezz.jei.library.load.PluginCallerTimerRunnable";
    private static final String WATCHDOG = "org.embeddedt.modernfix.world.IntegratedWatchdog";
    private static final String RENDER = "Render thread", SERVER = "Server thread";
    private static final int OTHER = 0, ENTRY = 1, RELOAD = 2;

    private enum Field {
        world, sync_issue, sync_fault, sync_incomplete, affix_mismatch,
        sync_entry_issue, sync_reload_issue, sync_other_issue,
        affix_failures, other_registry_failures, other_dynamic_errors,
        registry_render, registry_server, registry_other, payload_mentions, payload_records, payload_failures,
        client_task_errors, client_task_render, unbound_empty_mentions,
        unbound_empty_records, unbound_empty_errors, unbound_client_records, unbound_payload_records,
        affix_sync_starts, affix_sync_completions, affix_sync_unpaired,
        affix_sync_entry, affix_sync_reload, affix_sync_other, affix_sync_nonrender,
        affix_sync_fault_windows, affix_sync_unbound_windows, affix_sync_missing_registration,
        affix_reg_client, affix_reg_server, affix_reg_other, affix_last_client, affix_last_server,
        dfu_bypass, dfu_record_overlap, watchdog_slow_ticks, watchdog_dumps,
        jei_slow, jei_slow_ingredients, jei_slow_recipes, jei_slow_other,
        errors, fatals, fatal_markers, error_render, error_server, error_main, error_other,
        error_eventbus, error_loot, error_util, error_tag, error_advancement, error_datamap,
        error_geckolib, error_curios, error_bumblezone, error_entity_icon, error_patchouli,
        error_ironslib, error_watchdog, error_jei_timer, error_placebo, error_loop,
        error_network_registry, error_apotheosis, error_other_logger
    }
    // error_* partitions both ERROR and FATAL levels independently by thread and logger.
    private static Field loggerGroup(String name) {
        return switch(name) {
            case "net.neoforged.bus.EventBus" -> Field.error_eventbus;
            case "net.minecraft.world.level.storage.loot.LootDataType" -> Field.error_loot;
            case "net.minecraft.Util" -> Field.error_util;
            case "net.minecraft.tags.TagLoader" -> Field.error_tag;
            case "net.minecraft.advancements.AdvancementTree" -> Field.error_advancement;
            case "net.neoforged.neoforge.registries.DataMapLoader" -> Field.error_datamap;
            case "GeckoLib" -> Field.error_geckolib;
            case "Curios API" -> Field.error_curios;
            case "com.telepathicgrunt.the_bumblezone.Bumblezone" -> Field.error_bumblezone;
            case "dev.ftb.mods.ftblibrary.icon.EntityIconLoader" -> Field.error_entity_icon;
            case "patchouli" -> Field.error_patchouli;
            case "io.redspace.ironslib.IronsLib" -> Field.error_ironslib;
            case WATCHDOG -> Field.error_watchdog;
            case JEI -> Field.error_jei_timer;
            case "placebo" -> Field.error_placebo;
            case "net.minecraft.util.thread.BlockableEventLoop" -> Field.error_loop;
            case "net.neoforged.neoforge.network.registration.NetworkRegistry" -> Field.error_network_registry;
            case "apotheosis" -> Field.error_apotheosis;
            default -> Field.error_other_logger;
        };
    }
    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static final class Window {
        final int phase;
        boolean registered, fault, unbound;
        Window(int phase) { this.phase = phase; }
    }
    private static final class Audit {
        final long[] values = new long[Field.values().length];
        final Map<String,Window> active = new HashMap<>();
        private int phase = OTHER, step;
        private boolean serious, clientTask, payload, unbound;
        private Window current;
        Audit() {
            set(Field.affix_last_client, -1);
            set(Field.affix_last_server, -1);
        }
        long get(Field f) { return values[f.ordinal()]; }
        void set(Field f, long value) { values[f.ordinal()] = value; }
        void inc(Field f) { values[f.ordinal()]++; }
        private void flag(Field why, int when) {
            set(Field.sync_issue, 1);
            set(why, 1);
            set(switch (when) {
                case ENTRY -> Field.sync_entry_issue;
                case RELOAD -> Field.sync_reload_issue;
                default -> Field.sync_other_issue;
            }, 1);
        }
        private void failure() {
            flag(Field.sync_fault, phase);
            if (current != null && !current.fault) {
                inc(Field.affix_sync_fault_windows);
                current.fault = true;
            }
        }
        private void unpaired(int when) {
            inc(Field.affix_sync_unpaired);
            flag(Field.sync_incomplete, when);
        }
        private void boundary(String token) {
            int expected = switch (token) {
                case "menu" -> 0;
                case "menu_only", "open" -> 1;
                case "ready" -> 2;
                case "reload_request" -> 3;
                case "reload_client" -> 4;
                case "done" -> 5;
                default -> throw new AssertionError();
            };
            require(step == expected, "Repeated or out-of-order survey marker");
            step = token.equals("menu_only") ? 6 : expected + 1;
            if (token.equals("open")) set(Field.world, 1);
            phase = switch(token) {
                case "open" -> ENTRY;
                case "reload_request" -> RELOAD;
                default -> OTHER;
            };
        }
        private void sync(String thread, boolean start) {
            if (!thread.equals(RENDER)) inc(Field.affix_sync_nonrender);
            if (start) {
                inc(Field.affix_sync_starts);
                var previous = active.put(thread, new Window(phase));
                if (previous != null) unpaired(previous.phase);
                return;
            }
            inc(Field.affix_sync_completions);
            var w = active.remove(thread);
            if (w == null) { unpaired(phase); return; }
            if (!w.registered) {
                inc(Field.affix_sync_missing_registration);
                flag(Field.sync_incomplete, w.phase);
            }
            if (thread.equals(RENDER)) inc(switch (w.phase) {
                case ENTRY -> Field.affix_sync_entry;
                case RELOAD -> Field.affix_sync_reload;
                default -> Field.affix_sync_other;
            });
        }
        private void registration(String thread, int n) {
            if (current != null) current.registered = true;
            switch (thread) {
                case RENDER -> { inc(Field.affix_reg_client); set(Field.affix_last_client,n); }
                case SERVER -> { inc(Field.affix_reg_server); set(Field.affix_last_server,n); }
                default -> inc(Field.affix_reg_other);
            }
        }
        private void inspectText(String line) {
            // One payload failure or unbound record per level header, even when
            // both the wrapper and the cause contain the same exception text.
            for (int i=line.indexOf(PAYLOAD); i>=0; i=line.indexOf(PAYLOAD,i+PAYLOAD.length())) {
                inc(Field.payload_mentions);
                if (payload) continue;
                payload = true;
                inc(Field.payload_records);
                if (serious) {
                    inc(Field.payload_failures);
                    if (unbound) inc(Field.unbound_payload_records);
                    failure();
                }
            }
            for (int i=line.indexOf(EMPTY); i>=0; i=line.indexOf(EMPTY,i+EMPTY.length())) {
                inc(Field.unbound_empty_mentions);
                if (unbound) continue;
                unbound = true;
                inc(Field.unbound_empty_records);
                if (!serious) continue;
                inc(Field.unbound_empty_errors);
                if (clientTask) inc(Field.unbound_client_records);
                if (payload) inc(Field.unbound_payload_records);
                if (current != null && !current.unbound) {
                    current.unbound = true;
                    inc(Field.affix_sync_unbound_windows);
                }
                if (clientTask || payload || current != null) failure();
            }
        }
        void line(String line) {
            if (!line.startsWith("[")) { inspectText(line); return; }
            var h = HEADER.matcher(line);
            if (!h.find()) {
                require(!LOST.matcher(line).find(), "Unknown ERROR or FATAL header format");
                inspectText(line);
                return;
            }
            String thread=h.group(1), level=h.group(2), logger=h.group(3);
            String message=line.substring(h.end());
            if (logger.equals("STDOUT") && message.contains("FastDfuTest ")) {
                var p = PROBE.matcher(message);
                if (p.find()) boundary(p.group(1));
            }
            serious = level.equals("ERROR") || level.equals("FATAL");
            payload = unbound = clientTask = false;
            current = active.get(thread);
            if (serious) {
                inc(level.equals("ERROR") ? Field.errors : Field.fatals);
                inc(loggerGroup(logger));
                inc(switch (thread) {
                    case RENDER -> Field.error_render;
                    case SERVER -> Field.error_server;
                    case "main" -> Field.error_main;
                    default -> Field.error_other;
                });
            }
            if ("FATAL".equals(h.group(4))) inc(Field.fatal_markers);
            if (logger.equals("apotheosis") && message.startsWith("Registered ")) {
                var m = REGISTER.matcher(message);
                if (m.matches()) registration(thread, Integer.parseInt(m.group(1)));
            }
            if (logger.equals("placebo")) {
                if (message.stripTrailing().equals("Starting sync for affixes")) sync(thread,true);
                if (message.stripTrailing().equals("Completed sync for affixes")) sync(thread,false);
                if (message.startsWith(NETWORK)) {
                    inc(AFFIX_FAILURE.matcher(message).find() ? Field.affix_failures : Field.other_registry_failures);
                    inc(switch (thread) {
                        case RENDER -> Field.registry_render;
                        case SERVER -> Field.registry_server;
                        default -> Field.registry_other;
                    });
                    failure();
                } else if (serious && message.toLowerCase(Locale.ROOT).contains("dynamic registry")) {
                    inc(Field.other_dynamic_errors);
                    failure();
                }
            }
            if (message.contains("[fastdfucodecs] bypass DFU and criteria")) {
                inc(Field.dfu_bypass);
                if (OVERLAP.matcher(message).find()) inc(Field.dfu_record_overlap);
            }
            if (serious || level.equals("WARN")) {
                if (logger.equals(WATCHDOG)) {
                    if (message.startsWith("A single server tick has taken ")) inc(Field.watchdog_slow_ticks);
                    if (message.startsWith("Thread Dump:")) inc(Field.watchdog_dumps);
                }
                if (logger.equals(JEI) && message.contains("is running and has taken ")) {
                    inc(Field.jei_slow);
                    inc(message.startsWith("Registering ingredients:") ? Field.jei_slow_ingredients :
                            message.startsWith("Registering recipes:") ? Field.jei_slow_recipes : Field.jei_slow_other);
                }
            }
            if (serious && message.startsWith("Error executing task on Client")) {
                inc(Field.client_task_errors);
                if (thread.equals(RENDER)) inc(Field.client_task_render);
                clientTask = true;
                if (current != null) failure();
            }
            inspectText(message);
        }
        void finish() {
            require(step == 6, "Incomplete survey log");
            for (var w : active.values()) unpaired(w.phase);
            if (get(Field.world) == 1) {
                if (get(Field.affix_sync_entry) == 0) flag(Field.sync_incomplete, ENTRY);
                if (get(Field.affix_sync_reload) == 0 || get(Field.affix_last_server) < 0)
                    flag(Field.sync_incomplete, RELOAD);
            }
            long c=get(Field.affix_last_client), s=get(Field.affix_last_server);
            if (c >= 0 && s >= 0 && c != s) flag(Field.affix_mismatch, RELOAD);
            long total=get(Field.errors)+get(Field.fatals);
            require(total == get(Field.error_render)+get(Field.error_server)+get(Field.error_main)+get(Field.error_other),
                    "Error count by thread is inconsistent");
            require(total == Arrays.stream(values, Field.error_eventbus.ordinal(), values.length).sum(),
                    "Error count by logger is inconsistent");
        }
    }

    // Single-line CSV as emitted by Export-Csv. Embedded commas, '#' and doubled
    // quotes are data. Never split a field at a comment marker or echo a field.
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
    private record Trial(String block, String round, String version) {
        Trial {
            require(block.matches("[1-9][0-9]?") && round.matches("[12]") &&
                    version.matches("none|opcodes|prefixes|0[.]1[.](?:[6789]|10)"), "Unknown survey identity");
        }
        Path log(Path root) {
            Path dir=root.resolve(block+"-"+version).resolve("trials").resolve(round);
            Path log=dir.resolve("latest.log");
            require(Files.isRegularFile(log,LinkOption.NOFOLLOW_LINKS), "Missing trial log");
            return log;
        }
    }
    private static String header() {
        StringBuilder s = new StringBuilder("block,round,version");
        for (var f : Field.values()) s.append(',').append(f.name());
        return s.toString();
    }
    private static String row(Trial t, Audit a) {
        StringBuilder s = new StringBuilder(t.block).append(',').append(t.round).append(',').append(t.version);
        for (long n : a.values) s.append(',').append(n);
        return s.toString();
    }
    private static Audit inspect(Path file) throws IOException {
        var audit=new Audit();
        try (var reader=Files.newBufferedReader(file,StandardCharsets.UTF_8)) {
            for (String line; (line=reader.readLine())!=null;) audit.line(line);
            audit.finish();
        }
        return audit;
    }
    // Diagnostic runs use their own probe builds and are never inserted into
    // a paired survey. Identify each by ordinal only, never by a local path.
    private static void diagnostic(String[] args) throws IOException {
        require(args.length>1,"Supply at least one diagnostic log");
        StringBuilder data=new StringBuilder(header().replace("block,round,version,","sample,"));
        for(int i=1;i<args.length;i++){
            var audit=inspect(Path.of(args[i]));
            data.append('\n').append(i);
            for(long n:audit.values)data.append(',').append(n);
        }
        System.out.println(data);
    }
    private static void survey(Path root, Path report) throws IOException {
        var source = Files.readAllLines(report.resolve("trials.csv"),StandardCharsets.UTF_8);
        require(source.size() >= 2, "Empty trial table");
        var columns = csv(source.getFirst().replaceFirst("^\uFEFF",""));
        require(new HashSet<>(columns).size()==columns.size() && columns.containsAll(List.of("block","round","version")),
                "Duplicate or missing trial column");
        int block=columns.indexOf("block"), round=columns.indexOf("round"),
                version=columns.indexOf("version"), entered=columns.indexOf("entered_ms");
        Set<Trial> seen = new HashSet<>();
        var result = new ArrayList<String>();
        result.add(header());
        long worlds=0, affected=0;
        for (int i=1; i<source.size(); i++) {
            var fields=csv(source.get(i));
            require(fields.size()==columns.size(), "Invalid width in trial row "+i);
            var t = new Trial(fields.get(block),fields.get(round),fields.get(version));
            require(seen.add(t), "Repeated trial at row "+i);
            Audit audit;
            try {
                audit=inspect(t.log(root));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid survey log at trial row "+i, e);
            }
            boolean world=audit.get(Field.world)==1;
            require(!world || t.round.equals("2"), "World unexpectedly opened on first launch");
            if (entered>=0) {
                String timing=fields.get(entered);
                require(world ? timing.matches("[0-9]+(?:[.][0-9]+)?") : timing.isEmpty(),
                        "World timing disagrees with log at row "+i);
            }
            result.add(row(t,audit));
            worlds+=audit.get(Field.world);
            affected+=audit.get(Field.sync_issue);
        }
        Path target=report.resolve("issues.csv");
        Path tmp=Files.createTempFile(report,"issue-counts-",".tmp");
        try {
            Files.write(tmp,result,StandardCharsets.UTF_8);
            try {
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp,target,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
        System.out.println("Survey logs="+seen.size()+" worlds="+worlds+" sync_issue="+affected);
    }

    private static void testLine(Audit a, String thread, String level, String logger, String message) {
        a.line("[2712月2026 11:59:52.209] ["+thread+"/"+level+"] ["+logger+"]: "+message);
    }
    private static void marker(Audit a, String key) {
        testLine(a,RENDER,"INFO","STDOUT/","[probe:log:42]: FastDfuTest 100 "+key);
    }
    private static void sync(Audit a, boolean fail, boolean complete, int count) {
        testLine(a,RENDER,"INFO","placebo/","Starting sync for affixes");
        if (fail) {
            testLine(a,RENDER,"ERROR","placebo/",NETWORK+" Registry: affixes, Object ID: example:item");
            for (int i=0;i<2;i++) {
                if (i==0) testLine(a,RENDER,"ERROR","net.minecraft.util.thread.BlockableEventLoop/FATAL",
                        "Error executing task on Client");
                else testLine(a,RENDER,"ERROR","net.neoforged.neoforge.network.registration.NetworkRegistry/",
                        "Failed to process a synchronized task of the payload: "+PAYLOAD);
                a.line("java.util.concurrent.CompletionException: Trying to access "+EMPTY);
                a.line("\tat EXAMPLE/tool#1/call(Source.java:42)");
                a.line("Caused by: java.lang.NullPointerException: Trying to access "+EMPTY);
            }
        }
        testLine(a,RENDER,"INFO","apotheosis/","Registered "+count+" affixes.");
        if (complete) testLine(a,RENDER,"INFO","placebo/","Completed sync for affixes");
    }
    private static Audit fixture(boolean fail, boolean complete, int last) {
        var a=new Audit();
        marker(a,"menu");
        marker(a,"open");
        sync(a,false,true,99);
        marker(a,"ready ms=123.456 recipes=2");
        marker(a,"reload_request round=1");
        testLine(a,SERVER,"INFO","apotheosis/","Registered 99 affixes.");
        sync(a,fail,complete,last);
        marker(a,"reload_client round=1 ms=123.456 recipes=2");
        marker(a,"done");
        a.finish();
        return a;
    }
    private static void assertValue(Audit a, Field f, long wanted) {
        if (a.get(f)!=wanted) throw new AssertionError(f+" expected "+wanted+", saw "+a.get(f));
    }
    private static void reject(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException ok) { return; }
        throw new AssertionError("Input should have been rejected");
    }
    private static void test() {
        var good=fixture(false,true,99);
        assertValue(good,Field.sync_issue,0);
        assertValue(good,Field.affix_sync_completions,2);
        assertValue(good,Field.affix_last_client,99);
        assertValue(good,Field.affix_last_server,99);
        var bad=fixture(true,true,99);
        assertValue(bad,Field.sync_issue,1);
        assertValue(bad,Field.sync_reload_issue,1);
        assertValue(bad,Field.sync_entry_issue,0);
        assertValue(bad,Field.sync_incomplete,0);
        assertValue(bad,Field.affix_mismatch,0);
        assertValue(bad,Field.affix_failures,1);
        assertValue(bad,Field.client_task_errors,1);
        assertValue(bad,Field.payload_failures,1);
        assertValue(bad,Field.payload_mentions,1);
        assertValue(bad,Field.unbound_empty_errors,2);
        assertValue(bad,Field.unbound_empty_mentions,4);
        assertValue(bad,Field.unbound_empty_records,2);
        assertValue(bad,Field.affix_sync_unbound_windows,1);
        assertValue(bad,Field.affix_sync_fault_windows,1);
        assertValue(bad,Field.errors,3);
        assertValue(bad,Field.fatals,0);
        assertValue(bad,Field.fatal_markers,1);
        assertValue(fixture(false,false,99),Field.sync_incomplete,1);
        assertValue(fixture(false,true,98),Field.affix_mismatch,1);
        var menu=new Audit();
        testLine(menu,"main","INFO","STDERR/","[fastdfucodecs] bypass DFU and criteria exception: "+
                "Overlapping Mixin target com.mojang.serialization.codecs.RecordCodecBuilder");
        testLine(menu,"worker#42","FATAL","net.neoforged.bus.EventBus/EVENTBUS","Test only");
        testLine(menu,"worker/other","ERROR",JEI+"/","Registering recipes: example is running and has taken 5 seconds so far");
        testLine(menu,RENDER,"INFO",JEI+"/","Registering recipes: example took 7 seconds");
        testLine(menu,"watchdog","ERROR",WATCHDOG+"/","A single server tick has taken 40001, more than 40000 milliseconds");
        testLine(menu,"watchdog","ERROR",WATCHDOG+"/","Thread Dump:");
        testLine(menu,"main","INFO","placebo/","Loaded "+PAYLOAD);
        marker(menu,"menu");
        marker(menu,"menu_only");
        menu.finish();
        assertValue(menu,Field.sync_issue,0);
        assertValue(menu,Field.payload_records,1);
        assertValue(menu,Field.payload_failures,0);
        assertValue(menu,Field.affix_last_client,-1);
        assertValue(menu,Field.dfu_record_overlap,1);
        assertValue(menu,Field.error_eventbus,1);
        assertValue(menu,Field.fatals,1);
        assertValue(menu,Field.jei_slow,1);
        assertValue(menu,Field.watchdog_slow_ticks,1);
        assertValue(menu,Field.watchdog_dumps,1);
        var other=new Audit();
        testLine(other,SERVER,"ERROR","placebo/",NETWORK+" Registry: other, Object ID: example:item");
        assertValue(other,Field.other_registry_failures,1);
        assertValue(other,Field.sync_other_issue,1);
        require(csv("\"1\",2,\"#a,\"\"bc\"\"\",").equals(List.of("1","2","#a,\"bc\"","")), "CSV escaping");
        reject(()->csv("\"x"));
        reject(()->csv("x,\"x\"q"));
        reject(()->new Trial("1","2","../none"));
        reject(()->new Trial("1","2","0.1.9#"));
        require(header().split(",").length==row(new Trial("1","2","0.1.9"),bad).split(",").length,
                "Invalid report schema");
        System.out.println("Survey issue self-test passed");
    }

    public static void main(String[] args) throws IOException {
        if (args.length==0) test();
        else if (args[0].equals("--logs")) diagnostic(args);
        else if (args.length==2) survey(Path.of(args[0]),Path.of(args[1]));
        else throw new IllegalArgumentException("Expected survey-root and report-directory");
    }
}

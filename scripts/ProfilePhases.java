import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Read GameTest JFR files without exporting local paths, JVM arguments or individual thread data.
 * Usage: java scripts/ProfilePhases.java [label=]server.jfr ...
 *        java scripts/ProfilePhases.java --compare base.jfr candidate.jfr
 * 'all' covers the whole file. Every other phase is disjoint. Inclusive sites overlap each other.
 */
public final class ProfilePhases {
    private static final String RELOAD = "fastdfuprobe.Reload";
    private static final String DFU = "com.mojang.serialization.";
    private static final String MC = "net.minecraft.";
    private static final String RES = MC + "server.packs.resources.";
    private static final String BLOCK = MC + "world.level.block.";
    private static final String SHAPES = MC + "world.phys.shapes.";
    private final Map<String, Map<String, Count>> counts = new LinkedHashMap<>();
    private final List<Window> reloads = new ArrayList<>();
    private final List<Window> windows = new ArrayList<>();
    private Instant start, stop, probe, first, last;

    private record Window(String name, Instant begin, Instant end) {
        boolean contains(Instant at) {
            return !at.isBefore(begin) && at.isBefore(end);
        }
    }

    private static final class Count {
        long allocations, bytes, maxWeight, execution, truncated;
        void record(long weight, boolean cut) {
            if (weight < 0) execution++;
            else {
                allocations++;
                bytes += weight;
                maxWeight = Math.max(maxWeight, weight);
                if (cut) truncated++;
            }
        }

        void add(Count other) {
            allocations += other.allocations;
            bytes += other.bytes;
            maxWeight = Math.max(maxWeight, other.maxWeight);
            execution += other.execution;
            truncated += other.truncated;
        }
    }

    private static Instant min(Instant a, Instant b) {
        return a == null || a.isAfter(b) ? b : a;
    }

    private static Instant max(Instant a, Instant b) {
        return a == null || a.isBefore(b) ? b : a;
    }

    private void window(String name, Instant begin, Instant end) {
        if (!begin.isBefore(end)) return;
        windows.add(new Window(name, begin, end));
        var rows = new TreeMap<String, Count>();
        rows.put("total", new Count());
        if (counts.put(name, rows) != null) throw new IllegalStateException("Duplicate phase " + name);
    }

    // JFR events can arrive out of timestamp order, especially when a reload uses worker threads.
    private void locate(Path file) throws IOException {
        try (var recording = new RecordingFile(file)) {
            while (recording.hasMoreEvents()) {
                var e = recording.readEvent();
                first = min(first, e.getStartTime());
                last = max(last, e.getEndTime());
                switch (e.getEventType().getName()) {
                    case "jdk.JVMInformation" -> start = e.getInstant("jvmStartTime");
                    case "jdk.Shutdown" -> stop = e.getStartTime();
                    case "jdk.ClassLoad" -> {
                        if (e.getClass("loadedClass").getName().equals("probe.Probe")) probe = min(probe, e.getStartTime());
                    }
                    case RELOAD -> {
                        if (e.getDuration().isZero()) throw new IllegalStateException("Missing reload event duration");
                        reloads.add(new Window("reload_" + e.getInt("iteration"), e.getStartTime(), e.getEndTime()));
                    }
                }
            }
        }
        if (first == null) throw new IllegalArgumentException("Empty JFR");
        start = min(start, first);
        stop = max(stop, last.plusNanos(1));
        window("all", start, stop);
        reloads.sort(Comparator.comparing(Window::begin));
        if (probe != null && !reloads.isEmpty() && probe.isAfter(reloads.getFirst().begin())) {
            throw new IllegalStateException("Probe appears after first reload");
        }
        Instant cursor = start;
        if (probe != null) {
            window("startup", cursor, probe);
            cursor = probe;
        }
        if (reloads.isEmpty()) {
            window(probe == null ? "unmarked" : "post_probe_unmarked", cursor, stop);
            return;
        }
        int index = 0;
        for (Window r : reloads) {
            if (cursor.isAfter(r.begin())) throw new IllegalStateException("Overlapping reload intervals");
            window(index == 0 ? "before_reload" : "gap_" + index, cursor, r.begin());
            window(r.name(), r.begin(), r.end());
            cursor = r.end();
            index++;
        }
        window("after_reloads", cursor, stop);
    }

    private static String frameName(RecordedFrame frame) {
        var m = frame.getMethod();
        if (m == null) return "unknown";
        String owner = m.getType().getName();
        int hidden = owner.indexOf("$$Lambda");
        if (hidden >= 0) owner = owner.substring(0, hidden) + "$$Lambda";
        return owner + "." + m.getName();
    }

    // Mark each site once even when the stack contains recursion or synthetic bridge methods.
    private static Set<String> sites(RecordedEvent event, boolean allocation) {
        var result = new HashSet<String>();
        result.add("total");
        if (event.getStackTrace() == null) return result;
        String object = allocation ? event.getClass("objectClass").getName() : "";
        boolean chars = false, bytes = false, diagnostic = false;
        String readerCaller = null;
        String support = null, cacheCall = null, shape = null;
        int i = 0;
        for (var frame : event.getStackTrace().getFrames()) {
            String call = frameName(frame);
            boolean top = i++ == 0;
            if (call.equals("java.io.BufferedReader.<init>") && object.equals("[C")) chars = true;
            if (call.equals("sun.nio.cs.StreamDecoder.<init>") && object.equals("[B")) bytes = true;
            if (call.endsWith(".toString")) diagnostic = true;
            if (call.equals(DFU + "Codec.xmap") && diagnostic) result.add("dfu.xmap_render");
            if (call.startsWith(DFU)) {
                result.add("dfu.any");
                if (call.startsWith(DFU + "DataResult")) {
                    result.add("dfu.data_result");
                    if (top) result.add("leaf.data_result");
                }
                if (call.startsWith(DFU + "JsonOps")) {
                    result.add("dfu.json_ops");
                    if (top) result.add("leaf.json_ops");
                }
                if (call.startsWith(DFU + "codecs.RecordCodecBuilder") && call.endsWith(".decode"))
                    result.add("dfu.record_decode");
                if (call.endsWith(".decode") || call.endsWith(".parse")) result.add("dfu.decode");
                if (call.endsWith(".encode") || call.endsWith(".encodeStart")) result.add("dfu.encode");
                if (call.endsWith(".toString")) result.add("dfu.render");
                if (call.startsWith(DFU + "DataResult$Instance.ap")) result.add("dfu.ap");
            }
            if (call.startsWith(MC + "resources.RegistryOps") || call.startsWith(MC + "core.RegistryOps")) {
                result.add("dfu.registry_ops");
                if (top) result.add("leaf.registry_ops");
            }
            if (call.startsWith(MC + "resources.Registry") || call.startsWith(MC + "core.MappedRegistry")
                    || call.startsWith(MC + "core.HolderLookup")) result.add("registry.lookup_or_load");
            if (call.startsWith("com.google.gson.")) result.add("json.gson");
            if (call.startsWith(MC + "nbt.")) result.add("nbt.any");
            if (call.startsWith("dev.fastdfu.")) result.add("mod.any");
            if (call.startsWith("dev.fastdfu.SupportGrid.")) result.add("mod.support_grid");
            if (call.startsWith("dev.fastdfu.CriterionCodecs")) result.add("mod.criterion_codecs");
            if (call.startsWith(MC + "server.packs.") && (call.contains(".listResources")
                    || call.contains(".listResourceStacks"))) result.add("resource.list");
            if (call.equals(RES + "Resource.openAsReader") || call.equals(RES + "Resource.fastdfu$openJson")) {
                result.add("resource.reader");
                result.add(call.endsWith(".openAsReader") ? "reader.original" : "reader.optimized");
            }
            if (call.equals(RES + "Resource.open")) result.add("resource.stream");
            if (call.equals(MC + "world.level.block.Blocks.rebuildCache")) result.add("world.rebuild_block_cache");
            if (call.equals(BLOCK + "state.BlockBehaviour$BlockStateBase.initCache")) result.add("world.init_block_cache");
            if (call.equals(BLOCK + "state.BlockBehaviour$BlockStateBase$Cache.<init>"))
                cacheCall = "cache_bci." + frame.getBytecodeIndex();
            if (call.startsWith(BLOCK + "SupportType$") && call.endsWith(".isSupporting"))
                support = call.substring(BLOCK.length(), call.lastIndexOf('.'));
            if (call.equals(SHAPES + "Shapes.joinIsNotEmpty")) result.add("shape.join");
            if (call.equals(SHAPES + "Shapes.createIndexMerger")) result.add("shape.create_index_merger");
            if (call.equals(SHAPES + "IndirectMerger.<init>")) result.add("shape.indirect_merger");
            if (call.equals(SHAPES + "VoxelShape.getFaceShape")) result.add("shape.face");
            if (call.equals(BLOCK + "LightBlock.getShape")) result.add("shape.light_block");
            if (call.equals(BLOCK + "state.BlockBehaviour$BlockStateBase.getBlockSupportShape")) result.add("shape.get_support");
            if (shape == null && call.startsWith(SHAPES)) {
                shape = call.substring(SHAPES.length());
            }
            if (call.contains("advancements.") && call.endsWith(".Criterion.criterionCodec")) result.add("data.criterion");
            String task = switch (call) {
                case RES + "SimpleJsonResourceReloadListener.scanDirectory",
                     RES + "SimpleJsonResourceReloadListener.scanDirectoryWithModifier",
                     RES + "SimpleJsonResourceReloadListener.prepare" -> "json_scan";
                case MC + "resources.RegistryDataLoader.loadElementFromResource",
                     MC + "resources.RegistryLoadTask$PendingRegistration.loadFromResource" -> "registry_load";
                case MC + "tags.TagLoader.load" -> "tags";
                case "net.neoforged.neoforge.registries.DataMapLoader.readData" -> "neoforge_data_map";
                case MC + "world.item.crafting.RecipeManager.apply" -> "recipes";
                case MC + "world.level.storage.loot.LootDataType.deserialize" -> "loot";
                default -> null;
            };
            if (task != null) {
                result.add("data." + task);
                if (readerCaller == null && result.contains("resource.reader")) readerCaller = task;
            }
        }
        if (result.contains("resource.reader")) {
            String owner = readerCaller == null ? "other" : readerCaller;
            result.add("reader_caller." + owner);
            if (chars) {
                result.add("reader.buffer_chars");
                result.add("reader_chars_caller." + owner);
            }
            if (bytes) result.add("reader.decoder_bytes");
        }
        if (cacheCall != null) result.add(cacheCall);
        if (result.contains("world.init_block_cache") || cacheCall != null) {
            if (support != null) {
                result.add("cache." + support);
                if (result.contains("shape.join")) result.add("cache." + support + ".join");
                if (result.contains("mod.support_grid")) result.add("cache." + support + ".grid");
                if ((support.equals("SupportType$2") || support.equals("SupportType$3"))
                        && result.contains("shape.join")) result.add("cache.center_or_rigid.join");
            }
            if (shape != null) result.add("cache_innermost_shape." + shape);
        }
        if (result.contains("data.criterion") && result.contains("dfu.xmap_render")) result.add("data.criterion_xmap_render");
        if (object.equals(DFU + "DataResult$Success")) result.add("object.success");
        if (object.equals(DFU + "DataResult$Error")) result.add("object.error");
        if (object.equals("java.util.Optional") && result.contains("dfu.any")) result.add("object.dfu_optional");
        return result;
    }

    private void aggregate(Path file) throws IOException {
        try (var recording = new RecordingFile(file)) {
            while (recording.hasMoreEvents()) {
                var e = recording.readEvent();
                String kind = e.getEventType().getName();
                boolean allocation = kind.equals("jdk.ObjectAllocationSample");
                if (!allocation && !kind.equals("jdk.ExecutionSample")) continue;
                long weight = allocation ? e.getLong("weight") : -1;
                boolean cut = e.getStackTrace() != null && e.getStackTrace().isTruncated();
                var sites = sites(e, allocation);
                int matches = 0;
                for (Window phase : windows) {
                    if (!phase.contains(e.getStartTime())) continue;
                    matches++;
                    var rows = counts.get(phase.name());
                    for (String key : sites) rows.computeIfAbsent(key, k -> new Count()).record(weight, cut);
                }
                if (matches != 2) throw new IllegalStateException("Sample missing or overlapping phase");
            }
        }
    }

    private ProfilePhases(Path file) throws IOException {
        locate(file);
        aggregate(file);
    }

    private void write(String label) {
        if (!label.matches("[a-zA-Z0-9._-]+")) throw new IllegalArgumentException("Use a simple run label");
        for (var phase : windows) {
            long begin = Duration.between(start, phase.begin()).toMillis();
            long end = Duration.between(start, phase.end()).toMillis();
            counts.get(phase.name()).forEach((key, c) ->
                System.out.printf(Locale.ROOT, "%s,%s,%d,%d,%s,%d,%d,%d,%d,%d%n", label, phase.name(), begin, end,
                    key, c.allocations, c.bytes, c.maxWeight, c.execution, c.truncated));
        }
    }

    private Map<String, Count> group(String key) {
        if (!key.equals("reloads")) return counts.get(key);
        var result = new TreeMap<String, Count>();
        for (var r : reloads) counts.get(r.name()).forEach((site, count) ->
            result.computeIfAbsent(site, k -> new Count()).add(count));
        return result;
    }

    private static void compare(ProfilePhases base, ProfilePhases candidate) {
        if (base.probe == null || candidate.probe == null || base.reloads.isEmpty()
                || !base.reloads.stream().map(Window::name).toList().equals(candidate.reloads.stream().map(Window::name).toList()))
            throw new IllegalArgumentException("Need startup markers and matching nonempty reload series");
        System.out.println("phase,site,base_execution,candidate_execution,base_allocations,candidate_allocations,"
                + "base_weight_B,candidate_weight_B,base_max_B,candidate_max_B,base_truncated,candidate_truncated");
        for (String phase : List.of("startup", "reloads", "all")) {
            var first = base.group(phase);
            var second = candidate.group(phase);
            var sites = new TreeSet<>(first.keySet());
            sites.addAll(second.keySet());
            var zero = new Count();
            for (String site : sites) {
                Count a = first.getOrDefault(site, zero), b = second.getOrDefault(site, zero);
                System.out.printf(Locale.ROOT, "%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                        phase, site, a.execution, b.execution, a.allocations, b.allocations,
                        a.bytes, b.bytes, a.maxWeight, b.maxWeight, a.truncated, b.truncated);
            }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("ProfilePhases [label=]server.jfr ...");
        if (args[0].equals("--compare")) {
            if (args.length != 3) throw new IllegalArgumentException("ProfilePhases --compare base.jfr candidate.jfr");
            compare(new ProfilePhases(Path.of(args[1])), new ProfilePhases(Path.of(args[2])));
            return;
        }
        System.out.println("run,phase,start_ms,end_ms,site,allocation_samples,weight_B,largest_weight_B,execution_samples,truncated_allocations");
        for (String arg : args) {
            int equals = arg.indexOf('=');
            Path file = Path.of(arg.substring(equals + 1));
            String label = equals < 0 ? file.toAbsolutePath().getParent().getFileName().toString() : arg.substring(0, equals);
            new ProfilePhases(file).write(label);
        }
    }
}

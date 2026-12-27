package dev.fastdfu.verify;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Group JFR samples by innermost record decoder, never by a presumed anonymous class number. */
public final class ProfileThree {
    private static final String BUILDER = "com.mojang.serialization.codecs.RecordCodecBuilder";
    private static final String COMBINE = "com.mojang.serialization.DataResult$Instance.ap3";
    private static final String CRITERION = "net.minecraft.advancements.Criterion.criterionCodec";
    private static final String MOVED_CRITERION = "net.minecraft.advancements.triggers.Criterion.criterionCodec";
    private static final String XMAP = "com.mojang.serialization.Codec.xmap";
    private static final Set<String> PATHS = Set.of(
        CRITERION, MOVED_CRITERION,
        "net.minecraft.util.ExtraCodecs$StrictUnboundedMapCodec.decode",
        "com.mojang.serialization.codecs.BaseMapCodec.decode",
        "com.mojang.serialization.codecs.ListCodec.decode",
        "com.mojang.serialization.codecs.OptionalFieldCodec.decode",
        "com.mojang.serialization.codecs.KeyDispatchCodec.decode");
    private static final List<String> SHARED = List.of(
        "net.minecraft.util.datafix.fixes.WorldGenSettingsFix$StructureFeatureConfiguration",
        "net.minecraft.util.valueproviders.TrapezoidFloat",
        "net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement");
    private final Map<String, Map<String, Samples>> groups = new LinkedHashMap<>();
    private final String decoder;

    private ProfileThree(String decoder) {
        this.decoder = decoder + ".decode";
    }

    private static final class Samples {
        long allocation, weight, execution, truncatedAllocation;

        void add(RecordedEvent event) {
            if (event.getEventType().getName().equals("jdk.ObjectAllocationSample")) {
                allocation++;
                weight += event.getLong("weight");
                if (event.getStackTrace() != null && event.getStackTrace().isTruncated()) truncatedAllocation++;
            } else execution++;
        }
    }

    private void add(String group, String key, RecordedEvent event) {
        groups.computeIfAbsent(group, k -> new TreeMap<>()).computeIfAbsent(key, k -> new Samples()).add(event);
    }

    private static String name(RecordedFrame frame) {
        var method = frame.getMethod();
        if (method == null) return "unknown";
        String owner = method.getType().getName();
        int synthetic = owner.indexOf("$$Lambda");
        return (synthetic < 0 ? owner : owner.substring(0, synthetic) + "$$Lambda") + "." + method.getName();
    }

    private static String caller(List<RecordedFrame> frames, int index) {
        for (int i = index + 1; i < frames.size(); i++) {
            String method = name(frames.get(i));
            if (method.startsWith("net.minecraft.") || method.startsWith("net.neoforged.neoforge.registries.")) {
                return method;
            }
        }
        return "not-visible";
    }

    private void sample(RecordedEvent event) {
        add("coverage", "all", event);
        if (event.getStackTrace() == null) return;
        var frames = event.getStackTrace().getFrames();
        for (int i = 0; i < frames.size(); i++) {
            String method = name(frames.get(i));
            if (!method.startsWith(BUILDER) || !method.endsWith(".decode")) continue;
            add("innermost", method, event);
            if (!method.equals(decoder)) return;
            String inner = i == 0 ? "self" : name(frames.get(i - 1));
            String outer = caller(frames, i);
            add("ap3_bci", Integer.toString(frames.get(i).getBytecodeIndex()), event);
            add("ap3_callee", inner, event);
            add("ap3_caller", outer, event);
            add("ap3_parent", i + 1 < frames.size() ? name(frames.get(i + 1)) : "not-visible", event);
            var paths = new HashSet<String>();
            boolean string = false, xmap = false;
            for (int j = 0; j < i; j++) {
                String callee = name(frames.get(j));
                if (PATHS.contains(callee) && paths.add(callee)
                        && (callee.equals(CRITERION) || callee.equals(MOVED_CRITERION))) {
                    add("criterion_subpath", xmap ? (string ? "xmap_toString" : "xmap_other") : "other", event);
                    add("criterion_bci", Integer.toString(frames.get(i).getBytecodeIndex()), event);
                }
                if (!xmap && callee.endsWith(".toString")) string = true;
                if (callee.equals(XMAP)) xmap = true;
            }
            for (String path : paths) add("overlapping_inner_paths", path, event);
            for (String type : SHARED) {
                if (frames.stream().map(ProfileThree::name).anyMatch(n -> n.startsWith(type + ".")
                        || n.startsWith(type + "$$Lambda."))) {
                    add("visible_candidate", type, event);
                }
            }
            if (inner.equals(COMBINE)) {
                add("combine_callee", i == 1 ? "self" : name(frames.get(i - 2)), event);
                add("combine_caller", outer, event);
                add("combine_top", name(frames.getFirst()), event);
            }
            return;
        }
    }

    private void summarize(Path path) throws IOException {
        var candidates = new TreeMap<String, Samples>();
        SHARED.forEach(name -> candidates.put(name, new Samples()));
        groups.put("visible_candidate", candidates);
        try (var recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.ObjectAllocationSample", "jdk.ExecutionSample" -> sample(event);
                }
            }
        }
        if (!groups.containsKey("ap3_bci")) throw new IllegalStateException("No innermost " + decoder + " samples");
        System.out.println("group,key,allocation_samples,weight_B,execution_samples,truncated_allocation_samples");
        groups.forEach((group, rows) -> rows.entrySet().stream()
            .sorted(Comparator.comparingLong((Map.Entry<String, Samples> row) -> row.getValue().weight).reversed())
            .forEach(row -> {
                var s = row.getValue();
                System.out.printf("%s,%s,%d,%d,%d,%d%n", group, row.getKey(), s.allocation, s.weight,
                    s.execution, s.truncatedAllocation);
            }));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("ProfileThree <dfu.jar> <server.jfr> [named-mc.jar ...]");
        new ProfileThree(Verify.ap3Decoder(Path.of(args[0]))).summarize(Path.of(args[1]));
        var scanner = new ScanFactories(3);
        for (int i = 2; i < args.length; i++) scanner.scan(Path.of(args[i]));
    }
}

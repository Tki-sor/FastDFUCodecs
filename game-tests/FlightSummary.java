import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Aggregate samples without publishing machine paths, environment variables or raw recordings. */
public final class FlightSummary {
    private final Map<String, Samples> categories = new TreeMap<>();
    private final Map<String, Samples> decoders = new TreeMap<>();
    private Instant first = Instant.MAX, last = Instant.MIN;
    private long pauseNanos, metaspaceBytes, loads, unloads;

    private static final class Samples {
        long allocationSamples, estimatedBytes, executionSamples;

        void add(RecordedEvent event, boolean allocation) {
            if (allocation) {
                allocationSamples++;
                estimatedBytes += event.getLong("weight");
            } else executionSamples++;
        }

        void print(String name) {
            System.out.printf("%s,%d,%d,%d%n", name, allocationSamples, estimatedBytes, executionSamples);
        }
    }

    private void sample(RecordedEvent event, boolean allocation) {
        String category = "other";
        String decoder = null;
        if (event.getStackTrace() != null) for (var frame : event.getStackTrace().getFrames()) {
            var method = frame.getMethod();
            if (method == null) continue;
            String name = method.getType().getName();
            if (decoder == null && name.startsWith("com.mojang.serialization.codecs.RecordCodecBuilder")
                    && method.getName().equals("decode")) decoder = name + ".decode";
            // Classify once per sample by innermost matching frame. Decoder coverage is separate.
            if (!category.equals("other")) continue;
            if (name.startsWith("java.io.") || name.startsWith("sun.nio.") || name.startsWith("java.nio.file.")) {
                category = "io";
            } else if (name.startsWith("com.google.gson.") || name.startsWith("net.minecraft.nbt.")) {
                category = "json_nbt";
            } else if (name.startsWith("net.minecraft.") && (name.contains("Registry") || name.contains("HolderLookup"))) {
                category = "registry";
            } else if (name.startsWith("com.mojang.serialization.DataResult")
                    || name.startsWith("com.mojang.datafixers.kinds.Applicative")
                    || name.startsWith("com.mojang.datafixers.util.Function")) {
                category = "result_function";
            } else if (name.startsWith("com.mojang.serialization.") && method.getName().equals("decode")) {
                category = "decode";
            } else if (name.startsWith("dev.fastdfu.")) category = "mod";
        }
        categories.computeIfAbsent(category, k -> new Samples()).add(event, allocation);
        categories.computeIfAbsent("total", k -> new Samples()).add(event, allocation);
        if (decoder != null) decoders.computeIfAbsent(decoder, k -> new Samples()).add(event, allocation);
    }

    private void collect(Path recording) throws Exception {
        try (var reader = new RecordingFile(recording)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                if (event.getStartTime().isBefore(first)) first = event.getStartTime();
                if (event.getEndTime().isAfter(last)) last = event.getEndTime();
                switch (event.getEventType().getName()) {
                    case "jdk.ObjectAllocationSample" -> sample(event, true);
                    case "jdk.ExecutionSample" -> sample(event, false);
                    case "jdk.GCPhasePause" -> pauseNanos += event.getDuration().toNanos();
                    case "jdk.MetaspaceSummary" -> metaspaceBytes = Math.max(metaspaceBytes,
                            event.getLong("metaspace.used"));
                    case "jdk.ClassLoad" -> loads++;
                    case "jdk.ClassUnload" -> unloads++;
                }
            }
        }
        System.out.printf("# observation_ms=%d gc_pause_ns=%d peak_observed_metaspace_B=%d class_load_events=%d class_unload_events=%d%n",
                Duration.between(first, last).toMillis(), pauseNanos, metaspaceBytes, loads, unloads);
        System.out.println("category,allocation_samples,allocation_weight_B,execution_samples");
        categories.forEach((category, samples) -> samples.print(category));
        System.out.println("# Innermost RecordCodecBuilder.decode callers (overlap with totals above)");
        decoders.entrySet().stream().sorted(Comparator.comparingLong(
                (Map.Entry<String, Samples> entry) -> entry.getValue().estimatedBytes).reversed())
                .forEach(entry -> entry.getValue().print(entry.getKey()));
    }

    public static void main(String[] args) throws Exception {
        for (String file : args) {
            System.out.println("# " + file.replace('\\', '/'));
            new FlightSummary().collect(Path.of(file));
        }
    }
}

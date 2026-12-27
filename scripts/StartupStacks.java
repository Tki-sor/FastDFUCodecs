import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import jdk.jfr.consumer.*;

/** Inclusive stack markers for startup only. Never export raw class paths or event payloads. */
public final class StartupStacks {
    private enum Site {
        all, class_loading, bytecode_transform, class_initialization, mod_bootstrap,
        blocks_init, support_check, item_initialization, registry_load, resource_reload,
        serialization, migrations, gson, archive_io, file_io, world_generation, fastdfu
    }

    private static final class Count {
        int cpu, truncated, alloc;
        long bytes;
        void add(RecordedEvent e, boolean allocation) {
            if (allocation) {
                alloc++;
                bytes += e.getLong("weight");
            } else {
                cpu++;
                if (e.getStackTrace() != null && e.getStackTrace().isTruncated()) truncated++;
            }
        }
    }

    private static void classify(RecordedMethod method, EnumSet<Site> s) {
        String c=method.getType().getName(), m=method.getName();
        if (m.equals("<clinit>")) s.add(Site.class_initialization);
        if (c.equals("java.lang.ClassLoader") || c.startsWith("jdk.internal.loader.")
                || c.startsWith("java.net.URLClassLoader") || c.contains("ModuleClassLoader")
                || c.contains("TransformingClassLoader")) s.add(Site.class_loading);
        if (c.startsWith("org.objectweb.asm.") || c.startsWith("org.spongepowered.asm.")
                || c.startsWith("cpw.mods.modlauncher.ClassTransformer")) s.add(Site.bytecode_transform);
        if (c.startsWith("net.neoforged.fml.") || c.startsWith("cpw.mods.modlauncher.")) s.add(Site.mod_bootstrap);
        if (c.equals("net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase") && m.equals("initCache"))
            s.add(Site.blocks_init);
        if (c.startsWith("net.minecraft.world.level.block.SupportType") && m.equals("isSupporting"))
            s.add(Site.support_check);
        if (c.equals("net.minecraft.world.item.Items") && m.equals("<clinit>")) s.add(Site.item_initialization);
        if (c.startsWith("net.minecraft.resources.RegistryDataLoader") || c.startsWith("net.minecraft.core.registries."))
            s.add(Site.registry_load);
        if (c.startsWith("net.minecraft.server.packs.resources.") || c.startsWith("net.minecraft.tags.TagLoader")
                || c.startsWith("net.minecraft.server.ReloadableServerResources")
                || c.startsWith("net.minecraft.server.ReloadableServerRegistries")) s.add(Site.resource_reload);
        if (c.startsWith("com.mojang.serialization.")) s.add(Site.serialization);
        if (c.startsWith("net.minecraft.util.datafix.") || c.startsWith("com.mojang.datafixers.DataFixer"))
            s.add(Site.migrations);
        if (c.startsWith("com.google.gson.")) s.add(Site.gson);
        if (c.startsWith("java.util.zip.") || c.startsWith("jdk.nio.zipfs.") || c.startsWith("java.util.jar."))
            s.add(Site.archive_io);
        if (c.startsWith("java.io.") || c.startsWith("sun.nio.fs.") || c.startsWith("java.nio.file."))
            s.add(Site.file_io);
        if (c.startsWith("net.minecraft.world.level.levelgen.")) s.add(Site.world_generation);
        if (c.startsWith("dev.fastdfu.")) s.add(Site.fastdfu);
    }

    private static void read(Path file) throws IOException {
        var counts=new EnumMap<Site,Count>(Site.class);
        for (var s: Site.values()) counts.put(s,new Count());
        Instant start=null, ready=null;
        try (var events=new RecordingFile(file)) {
            while (events.hasMoreEvents()) {
                var event=events.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.JVMInformation" -> start=event.getInstant("jvmStartTime");
                    case "jdk.ClassLoad" -> {
                        if (event.getClass("loadedClass").getName().equals("probe.Probe")
                                && (ready==null || ready.isAfter(event.getStartTime()))) ready=event.getStartTime();
                    }
                }
            }
        }
        if (start==null || ready==null) throw new IllegalArgumentException("Missing startup markers in " + file);
        try (var events=new RecordingFile(file)) {
            while (events.hasMoreEvents()) {
                var event=events.readEvent();
                if (!event.getStartTime().isBefore(ready) || event.getStartTime().isBefore(start)) continue;
                String type=event.getEventType().getName();
                boolean alloc=type.equals("jdk.ObjectAllocationSample");
                if (!alloc && !type.equals("jdk.ExecutionSample")) continue;
                var seen=EnumSet.of(Site.all);
                if (event.getStackTrace()!=null) for (var f:event.getStackTrace().getFrames()) {
                    if (f.getMethod()!=null) classify(f.getMethod(),seen);
                }
                for (var s:seen) counts.get(s).add(event,alloc);
            }
        }
        for (var s:Site.values()) {
            Count c=counts.get(s);
            System.out.printf(Locale.ROOT,"%s,%d,%s,%d,%d,%d,%d%n",file.getParent().getFileName(),
                    Duration.between(start,ready).toMillis(),s,c.cpu,c.truncated,c.alloc,c.bytes);
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length==0) throw new IllegalArgumentException("Pass one or more GameTest JFR files");
        System.out.println("recording,probe_class_ms,marker,execution_samples,truncated_execution,allocation_samples,weight_B");
        for (String file:args) read(Path.of(file));
    }
}

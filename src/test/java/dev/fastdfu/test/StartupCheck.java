package dev.fastdfu.test;

import dev.fastdfu.Options;
import dev.fastdfu.Stats;
import dev.fastdfu.transform.Plugin;
import java.util.Set;

/** Separate JVM with the packaged mod on the classpath, without the main classes directory. */
public final class StartupCheck {
    private static void checkDfuOverlap(Set<String> expected, String game, String loader) {
        var plugin = new Plugin();
        plugin.onLoad("dev.fastdfu.mixin");
        // ATM10 has a RecordCodecBuilder mixin. Report it before getMixins, as
        // Mixin 0.8.7 does, and verify that other conflicts are still handled.
        boolean mapped = game.equals("1.21.1") && loader.equals("fabric");
        String cube = mapped ? "net.minecraft.class_249" : "net.minecraft.world.phys.shapes.CubeVoxelShape";
        var conflicts = new java.util.LinkedHashSet<String>();
        conflicts.add("com.mojang.serialization.codecs.RecordCodecBuilder");
        conflicts.add(cube);
        conflicts.add("net.minecraft.util.datafix.DataFixers");
        plugin.acceptTargets(Set.of(), conflicts);
        var wanted = new java.util.HashSet<>(expected);
        wanted.removeIf(name -> !(name.startsWith("Json") || name.startsWith("Support")
                || name.equals("JoinAnchor") || name.equals("BootstrapAnchor"))
                || name.startsWith("SupportCube"));
        if (!Set.copyOf(plugin.getMixins()).equals(wanted))
            throw new AssertionError("Unexpected DFU overlap handling " + plugin.getMixins());
        String prefix = "dev.fastdfu.mixin.";
        String resource = mapped ? "net.minecraft.class_3298" : "net.minecraft.server.packs.resources.Resource";
        String suffix = mapped ? "InterAnchor" : "Anchor";
        if (!plugin.shouldApplyMixin(resource, prefix + "JsonResource" + suffix)
                || plugin.shouldApplyMixin("net.minecraft.util.datafix.DataFixers",prefix+"BootstrapAnchor")
                        != expected.contains("BootstrapAnchor")
                || plugin.shouldApplyMixin(cube, prefix + "SupportCube" + suffix)
                || plugin.shouldApplyMixin("net.minecraft.util.valueproviders.ClampedNormalInt", prefix + "IntAnchor")
                || plugin.shouldApplyMixin("com.mojang.serialization.Codec", prefix + "FieldAnchor"))
            throw new AssertionError("Unexpected mixin selection after DFU overlap");
    }

    private static void checkReaders(Plugin plugin, String game, String loader) {
        boolean v8 = game.equals("1.21.1");
        boolean mapped = v8 && loader.equals("fabric");
        boolean allow = v8 && loader.equals("neoforge");
        String resource = mapped ? "net.minecraft.class_3298" : "net.minecraft.server.packs.resources.Resource";
        String scan = mapped ? "net.minecraft.class_4309" : "net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener";
        String tag = mapped ? "net.minecraft.class_3503" : "net.minecraft.tags.TagLoader";
        String registry = mapped ? "net.minecraft.class_7655" : "net.minecraft.resources.RegistryDataLoader";
        String suffix = mapped ? "InterAnchor" : "Anchor";
        plugin.acceptTargets(Set.of(), Set.of(scan, tag, registry));
        var after = plugin.getMixins();
        if (!after.contains("JsonResource" + suffix) || after.contains("JsonScan" + suffix) != allow
                || after.contains("JsonTag" + suffix) != allow || after.contains("JsonRegistry" + suffix) != allow)
            throw new AssertionError("Unexpected consumer overlap handling " + after);
        plugin.acceptTargets(Set.of(), Set.of(resource));
        if (plugin.getMixins().stream().anyMatch(hook -> hook.startsWith("Json")))
            throw new AssertionError("Overlapping Resource retained a reader");
        if (allow) {
            // Include the conflicting resource in the same batch as a consumer.
            var both = new Plugin();
            both.onLoad("dev.fastdfu.mixin");
            both.acceptTargets(Set.of(), Set.of(scan, resource, "net.minecraft.advancements.Criterion"));
            var active = both.getMixins();
            if (active.isEmpty() || active.contains("CriteriaAnchor")
                    || active.stream().anyMatch(hook -> hook.startsWith("Json")))
                throw new AssertionError("Unexpected mixed overlap handling " + active);
        }
    }

    public static void main(String[] args) {
        boolean enabled = !args[2].equals("disabled");
        boolean strict = args[2].equals("priorityStrict");
        boolean priority = enabled && !args[2].equals("priorityOff");
        if (args[2].equals("default") && System.getProperties().stringPropertyNames().stream()
                .anyMatch(k -> k.startsWith("fastdfucodecs."))) {
            throw new AssertionError("Default startup received a mod property");
        }
        String jar = Plugin.class.getProtectionDomain().getCodeSource().getLocation().getPath();
        if (!jar.endsWith("+" + args[0] + "-" + args[1] + ".jar"))
            throw new AssertionError("Wrong mod artifact " + jar);
        if (Options.ENABLED != enabled || Options.MERGE != enabled || Options.PLAN != enabled
                || Options.THRESHOLD != 256 || !Options.HANDLES || Options.DIAGNOSTICS || Options.STRICT!=strict)
            throw new AssertionError("Unexpected startup configuration " + args[2]);
        var plugin = new Plugin();
        plugin.onLoad("dev.fastdfu.mixin");
        var actual = plugin.getMixins();
        Set<String> wanted = !enabled ? Set.of() : args[1].equals("neoforge")
                ? Set.of("IntAnchor", "FloatAnchor")
                : Set.of("DecodeAnchor", "FieldAnchor", "FactoryAnchor", "ApplyAnchor");
        if (Options.JSON != enabled || Options.CRITERIA != enabled || Options.SUPPORT != enabled
                || Options.JOIN != enabled || Options.STATIONS != enabled || Options.BOOTSTRAP_PRIORITY != priority)
            throw new AssertionError("Unexpected data loading options");
        var expected = new java.util.HashSet<>(wanted);
        if (enabled) {
            boolean v8 = args[0].equals("1.21.1");
            String suffix = v8 && args[1].equals("fabric") ? "InterAnchor" : "Anchor";
            for (String hook : Set.of("JsonResource","JsonTag","JsonScan","Criteria",
                    "SupportCenter","SupportRigid","SupportCube","SupportSlice")) expected.add(hook + suffix);
            if (v8) expected.add("JsonRegistry" + suffix);
            if (v8 && args[1].equals("neoforge")) {
                expected.add("JoinAnchor");
                if (priority) expected.add("BootstrapAnchor");
            }
        }
        if (!expected.equals(Set.copyOf(actual)) || expected.size() != actual.size())
            throw new AssertionError("Unexpected mixins " + actual);
        for (String name : actual) {
            if (Plugin.class.getClassLoader().getResource("dev/fastdfu/mixin/" + name + ".class") == null)
                throw new AssertionError("Missing anchor " + name);
        }
        Stats.LINKED.hit();
        Stats.LINK_NANOS.add(200);
        if (Stats.LINKED.count() != 0 || Stats.LINK_NANOS.count() != 0)
            throw new AssertionError("Diagnostics active by default");
        if (strict) {
            String target="net.minecraft.util.datafix.DataFixers";
            try {
                plugin.acceptTargets(Set.of(),Set.of(target));
                throw new AssertionError("Strict mode accepted bootstrap overlap");
            } catch (IllegalStateException expectedConflict) {
                if (!expectedConflict.getMessage().equals("Overlapping Mixin target "+target)) throw expectedConflict;
            }
        } else if (enabled) {
            checkDfuOverlap(expected, args[0], args[1]);
            plugin.acceptTargets(Set.of(), Set.of("com.mojang.serialization.CodecExtras", "other.mod.Target"));
            if (!actual.equals(plugin.getMixins())) throw new AssertionError("Unrelated target rejected");
            checkReaders(plugin, args[0], args[1]);
            // Both loaders still guard non-anchor DFU dependencies. Exercise
            // Mixin's dotted binary names as well as slash-separated class names.
            String dependency = args[1].equals("neoforge")
                    ? "com.mojang.serialization.DataResult$Success" : "com/mojang/serialization/DataResult$Success";
            plugin.acceptTargets(Set.of(), Set.of(dependency));
            var remaining = plugin.getMixins();
            if (remaining.isEmpty() || remaining.stream().anyMatch(hook -> !hook.startsWith("Support")
                    && !hook.equals("JoinAnchor") && !hook.equals("BootstrapAnchor")))
                throw new AssertionError("Missed overlap " + dependency + " " + remaining);
        }
        System.out.println("Startup passed " + String.join(" ", args) + " anchors=" + actual.size());
    }
}

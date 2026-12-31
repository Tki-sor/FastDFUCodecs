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
        conflicts.add("net.minecraft.server.packs.PathPackResources");
        conflicts.add("net.minecraft.world.phys.shapes.DiscreteVoxelShape");
        plugin.acceptTargets(Set.of(), conflicts);
        var wanted = new java.util.HashSet<>(expected);
        wanted.removeIf(name -> !(name.startsWith("Json") || name.startsWith("Support")
                || name.equals("JoinAnchor") || name.equals("GridLayoutAnchor") || name.equals("BootstrapAnchor") || name.equals("PackPathAnchor"))
                || name.startsWith("SupportCube"));
        if (!Set.copyOf(plugin.getMixins()).equals(wanted))
            throw new AssertionError("Unexpected DFU overlap handling " + plugin.getMixins());
        String prefix = "dev.fastdfu.mixin.";
        String resource = mapped ? "net.minecraft.class_3298" : "net.minecraft.server.packs.resources.Resource";
        String suffix = mapped ? "InterAnchor" : "Anchor";
        if (!plugin.shouldApplyMixin(resource, prefix + "JsonResource" + suffix)
                || plugin.shouldApplyMixin("net.minecraft.util.datafix.DataFixers",prefix+"BootstrapAnchor")
                        != expected.contains("BootstrapAnchor")
                || plugin.shouldApplyMixin("net.minecraft.server.packs.PathPackResources",prefix+"PackPathAnchor")
                        != expected.contains("PackPathAnchor")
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

    @SuppressWarnings("unchecked")
    private static void checkLibraryOverlap() throws ReflectiveOperationException {
        var field=Plugin.class.getDeclaredField("hooks");
        field.setAccessible(true);
        var dependencies=java.util.Map.of(
                "MenuCopyAnchor",Set.of("com.google.common.base.Suppliers","com.google.common.base.Suppliers$NonSerializableMemoizingSupplier"),
                "InventoryPartsAnchor",Set.of("com.google.common.collect.RegularImmutableList","com.google.common.collect.ImmutableList"),
                "EmptyMapAnchor",Set.of("it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap",
                        "it.unimi.dsi.fastutil.objects.Reference2ObjectMaps","it.unimi.dsi.fastutil.objects.Reference2ObjectMaps$EmptyMap",
                        "it.unimi.dsi.fastutil.objects.Reference2ObjectFunctions$EmptyFunction","it.unimi.dsi.fastutil.objects.ObjectArrays"));
        for(var entry:dependencies.entrySet()) for(String name:entry.getValue()) for(char separator:new char[]{'.','/'}) {
            var test=new Plugin();
            var hooks=(java.util.Map<String,String>)field.get(test);
            for(String anchor:dependencies.keySet())hooks.put("fixture."+anchor,anchor);
            test.acceptTargets(Set.of(),Set.of(name+"Other"));
            if(hooks.size()!=3)throw new AssertionError("Unrelated dependency "+name);
            test.acceptTargets(Set.of(),Set.of(name.replace('.',separator)));
            if(hooks.size()!=2 || hooks.containsValue(entry.getKey()))
                throw new AssertionError("Library overlap "+name);
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        boolean enabled = !args[2].equals("disabled");
        boolean strict = args[2].equals("priorityStrict");
        boolean priority = enabled && !args[2].equals("priorityOff");
        boolean inventory = enabled && !args[2].equals("inventoryOff");
        boolean packPaths = enabled && !args[2].equals("packPathsOff");
        boolean rules = enabled && !args[2].equals("ruleWritesOff");
        boolean resourceful = enabled && !args[2].equals("resourcefulOff");
        boolean join = enabled && !args[2].equals("joinOff");
        boolean cache = join && !args[2].equals("cacheOff");
        boolean grid = cache && !args[2].equals("gridOff");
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
                || Options.INVENTORY_PARTS != inventory || Options.MENU_COPIES != inventory
                || Options.RECIPE_ARENA != inventory
                || Options.PACK_PATHS != packPaths || Options.VERIFY_PACK_PATHS
                || Options.RULE_WRITES != rules
                || Options.RESOURCEFUL_FACTORIES != resourceful || Options.FACTORIES != enabled
                || Options.EMPTY_MAP != inventory || Options.EMPTY_RESTORE != inventory || Options.SLOT_TAGS != inventory
                || Options.EMPTY_GEMS != inventory || Options.JEI_GROUPS != inventory || Options.MERRY != join
                || Options.GRID_RUNS != grid || Options.VOXEL_CACHE != cache
                || Options.JOIN != join || Options.STATIONS != enabled || Options.BOOTSTRAP_PRIORITY != priority)
            throw new AssertionError("Unexpected data loading options");
        var expected = new java.util.HashSet<>(wanted);
        if (enabled) {
            boolean v8 = args[0].equals("1.21.1");
            String suffix = v8 && args[1].equals("fabric") ? "InterAnchor" : "Anchor";
            for (String hook : Set.of("JsonResource","JsonTag","JsonScan","Criteria",
                    "SupportCenter","SupportRigid","SupportCube","SupportSlice")) expected.add(hook + suffix);
            if (v8) expected.add("JsonRegistry" + suffix);
            if (v8 && args[1].equals("neoforge")) {
                if (join) {
                    expected.add("JoinAnchor");
                    expected.add("GridLayoutAnchor");
                }
                if (priority) expected.add("BootstrapAnchor");
                if (packPaths) expected.add("PackPathAnchor");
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
            if(args[0].equals("1.21.1") && args[1].equals("neoforge"))checkLibraryOverlap();
            plugin.acceptTargets(Set.of(), Set.of("com.mojang.serialization.CodecExtras", "other.mod.Target"));
            if (!actual.equals(plugin.getMixins())) throw new AssertionError("Unrelated target rejected");
            checkReaders(plugin, args[0], args[1]);
            // Both loaders still guard non-anchor DFU dependencies. Exercise
            // Mixin's dotted binary names as well as slash-separated class names.
            String dependency = args[1].equals("neoforge")
                    ? "com.mojang.serialization.DataResult$Success" : "com/mojang/serialization/DataResult$Success";
            plugin.acceptTargets(Set.of(), Set.of(dependency));
            var remaining = plugin.getMixins();
            var independent = new java.util.HashSet<>(expected);
            independent.removeAll(wanted);
            independent.removeIf(hook -> hook.startsWith("Json") || hook.startsWith("Criteria"));
            if (remaining.size()!=independent.size() || !Set.copyOf(remaining).equals(independent))
                throw new AssertionError("Missed overlap " + dependency + " " + remaining);
        }
        System.out.println("Startup passed " + String.join(" ", args) + " anchors=" + actual.size());
    }
}

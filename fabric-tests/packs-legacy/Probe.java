package dev.fastdfuprobe;

import com.mojang.serialization.JsonOps;
import net.minecraft.class_156;
import net.minecraft.class_2170;
import net.minecraft.class_3286;
import net.minecraft.class_5350;
import net.minecraft.class_6796;
import net.minecraft.class_6860;
import net.minecraft.class_7237;
import net.minecraft.class_7659;
import net.minecraft.class_7712;
import net.minecraft.class_7780;
import net.minecraft.class_8580;

import java.nio.file.Path;

/** 1.21.1 Fabric intermediary names, verified against the remapped server JAR. */
public final class Probe {
    private record Loaded(class_6860 resources, class_5350 data, class_7780<class_7659> registries,
                          class_7712 configuration) {}

    private static void checkIds(Loaded world) {
        var ops = world.registries().method_45926().method_57093(JsonOps.INSTANCE);
        var placed = class_6796.field_35730; // PlacedFeature.CODEC
        for (int i = 0; i < 384; i++) {
            var id = ops.createString("fastdfuprobe:coal_" + i);
            var holder = placed.parse(ops, id).getOrThrow();
            if (!holder.method_40227() || !id.equals(placed.encodeStart(ops, holder).getOrThrow())) {
                throw new AssertionError("unbound placed feature " + id);
            }
        }
    }

    public static void run() throws ReflectiveOperationException {
        // ServerPacksSource.createPackRepository and WorldLoader.InitConfig
        var repository = class_3286.method_45286(Path.of("pack-fixture"), new class_8580(path -> false));
        var config = new class_7237.class_6906(
                new class_7237.class_7238(repository, class_7712.field_40260, false, true),
                class_2170.class_5364.field_25420, 2);
        long before = ProbeChecks.snapshot("before-load");
        // Util.blockUntilDone + WorldLoader.load
        Loaded loaded = class_156.<Loaded>method_43499(executor -> class_7237.method_42098(config,
                context -> new class_7237.class_7661<>(context.comp_988(), context.comp_990()),
                Loaded::new, class_156.method_18349(), executor)).join();
        try (var resources = loaded.resources()) {
            long executed = ProbeChecks.snapshot("after-load-before-lookup") - before;
            System.out.println("[packs] selected=" + repository.method_29210() + " worldgen-executions=" + executed);
            checkIds(loaded);
            ProbeChecks.checkLoad(executed);
            for (int round = 1; round <= 2; round++) {
                // PackConfig.createResourceManager + ReloadableServerResources.loadResources
                try (var manager = config.comp_634().method_42099().getSecond()) {
                    var reloaded = class_156.<class_5350>method_43499(executor -> class_5350.method_29466(
                            manager, loaded.registries(), loaded.configuration().comp_1011(),
                            config.comp_361(), config.comp_362(), class_156.method_18349(), executor)).join();
                    reloaded.method_40421(); // updateRegistryTags
                    checkIds(loaded);
                    ProbeChecks.snapshot("resource-reload-" + round);
                }
            }
            System.out.println("[fabric-probe] PASS mc=1.21.1 worldgen-ids=384 resource-reloads=2");
        }
    }
}

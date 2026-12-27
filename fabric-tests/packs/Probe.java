package dev.fastdfuprobe;

import com.mojang.serialization.JsonOps;
import net.minecraft.commands.Commands;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.util.Util;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.validation.DirectoryValidator;

import java.nio.file.Path;
import java.util.List;

/** Loads real server data without starting a server or creating a level. */
public final class Probe {
    private record Loaded(CloseableResourceManager resources, ReloadableServerResources data,
                          LayeredRegistryAccess<RegistryLayer> registries,
                          WorldDataConfiguration configuration) {}

    private static void checkIds(Loaded world) {
        var ops = world.registries().compositeAccess().createSerializationContext(JsonOps.INSTANCE);
        for (int i = 0; i < 384; i++) {
            var id = ops.createString("fastdfuprobe:coal_" + i);
            var holder = PlacedFeature.CODEC.parse(ops, id).getOrThrow();
            if (!holder.isBound() || !id.equals(PlacedFeature.CODEC.encodeStart(ops, holder).getOrThrow())) {
                throw new AssertionError("unbound placed feature " + id);
            }
        }
    }

    public static void run() throws ReflectiveOperationException {
        var repository = ServerPacksSource.createPackRepository(Path.of("pack-fixture"), new DirectoryValidator(path -> false));
        var config = new WorldLoader.InitConfig(
                new WorldLoader.PackConfig(repository, WorldDataConfiguration.DEFAULT, false, true),
                Commands.CommandSelection.DEDICATED, LevelBasedPermissionSet.OWNER);
        long before = ProbeChecks.snapshot("before-load");
        Loaded loaded = Util.<Loaded>blockUntilDone(executor -> WorldLoader.load(config,
                context -> new WorldLoader.DataLoadOutput<>(context.dataConfiguration(), context.datapackDimensions()),
                Loaded::new, Util.backgroundExecutor(), executor)).join();
        try (var resources = loaded.resources()) {
            long executed = ProbeChecks.snapshot("after-load-before-lookup") - before;
            System.out.println("[packs] selected=" + repository.getSelectedIds() + " worldgen-executions=" + executed);
            checkIds(loaded);
            ProbeChecks.checkLoad(executed);
            for (int round = 1; round <= 2; round++) {
                try (var manager = config.packConfig().createResourceManager().getSecond()) {
                    var reloaded = Util.<ReloadableServerResources>blockUntilDone(executor ->
                            ReloadableServerResources.loadResources(manager, loaded.registries(), List.of(),
                                    loaded.configuration().enabledFeatures(), config.commandSelection(),
                                    config.functionCompilationPermissions(), Util.backgroundExecutor(), executor)).join();
                    reloaded.updateComponentsAndStaticRegistryTags();
                    checkIds(loaded);
                    ProbeChecks.snapshot("resource-reload-" + round);
                }
            }
            System.out.println("[fabric-probe] PASS mc=" + System.getProperty("probe.mc")
                    + " worldgen-ids=384 resource-reloads=2");
        }
    }
}

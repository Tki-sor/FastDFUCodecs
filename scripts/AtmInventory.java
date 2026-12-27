package fastdfuprobe.atm;

import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

/** Separate, untimed investigation. Export sorted recipe keys only to the disposable game copy. */
@Mod("fastdfuatmprobe")
public final class AtmInventory {
    private volatile boolean opened, finished;
    private boolean closing;
    public AtmInventory() {
        if (!Files.isRegularFile(Path.of(".fastdfu-test")) || !Files.isRegularFile(Path.of("saves/benchmark/level.dat"))) return;
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::inspect);
    }

    private static void stats(String at) {
        try {
            Object summary = Class.forName("dev.fastdfu.Stats").getMethod("summary").invoke(null);
            Files.writeString(Path.of("inventory-counts.txt"), at + " " + summary + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (ClassNotFoundException absent) {
            System.out.println("AtmInventory baseline");
        } catch (ReflectiveOperationException | IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (closing) return;
        if (finished) {
            closing = true;
            mc.stop();
        } else if (!opened && mc.isGameLoadFinished() && mc.getOverlay() == null && mc.screen instanceof TitleScreen) {
            opened = true;
            stats("menu");
            mc.createWorldOpenFlows().openWorld("benchmark", () -> finished = true);
        }
    }

    private void inspect(ServerStartedEvent event) {
        if (!opened || finished) return;
        var server = event.getServer();
        var parsed = server.getRecipeManager().getRecipes().stream().map(r -> r.id().toString()).sorted().toList();
        var sources = server.getResourceManager().listResources("recipe", id -> id.getPath().endsWith(".json"));
        var files = sources.entrySet().stream().map(e -> {
            var id = e.getKey();
            String path = id.getPath();
            return id.getNamespace() + ":" + path.substring(7, path.length() - 5) + "\t" + e.getValue().sourcePackId();
        }).sorted().toList();
        if (parsed.isEmpty() || files.isEmpty()) throw new IllegalStateException("Empty recipe inventory");
        try {
            Files.write(Path.of("inventory-recipes.txt"), parsed, StandardOpenOption.CREATE_NEW);
            Files.write(Path.of("inventory-files.txt"), files, StandardOpenOption.CREATE_NEW);
            stats("server_started");
            System.out.printf("AtmInventory resources=%d parsed=%d%n", files.size(), parsed.size());
        } catch (IOException error) {
            throw new IllegalStateException(error);
        } finally {
            finished = true;
        }
    }
}

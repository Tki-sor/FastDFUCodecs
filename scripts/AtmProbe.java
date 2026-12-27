package fastdfuprobe.atm;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RecipesUpdatedEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Test fixture only. Installed in disposable copies of ATM10 with a single-player level named benchmark. */
@Mod("fastdfuatmprobe")
public final class AtmProbe {
    private static final Path MARK = Path.of(".fastdfu-test");
    private static final int ROUNDS = Integer.getInteger("atmtiming.reloads", 1);
    private static final boolean MEASURE = Boolean.getBoolean("atmtiming.observe");
    private long menu, open, last;
    private int phase, iteration;
    private volatile int packets;
    private int before;
    private volatile long start, end;
    private volatile Throwable failure;
    private String screen = "";
    private boolean worldFrame;
    public AtmProbe() {
        boolean menu = Boolean.getBoolean("atmtiming.menuOnly") && Files.isRegularFile(Path.of(".fastdfu-menu"));
        if (!Files.isRegularFile(MARK) || (!menu && !Files.isRegularFile(Path.of("saves/benchmark/level.dat")))) return;
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::recipes);
        log("constructor");
    }
    private static synchronized void log(String event) {
        String row = ManagementFactory.getRuntimeMXBean().getUptime() + " " + event;
        try {
            Files.writeString(Path.of("probe.txt"), row + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        System.out.println("FastDfuTest " + row);
        if (MEASURE) {
            String phase=event.substring(0,event.indexOf(' ')<0?event.length():event.indexOf(' '));
            switch(phase) {
                case "menu","open","ready","reload_request","reload_client","done" -> log(AtmMetrics.capture(phase));
                default -> {}
            }
        }
    }
    private static String ms(long ns) { return String.format(Locale.ROOT, "%.3f", ns / 1e6); }
    private static void trace(Throwable t) {
        t.printStackTrace(System.err);
        var root = t;
        for (int n=0; n<12 && root.getCause()!=null; n++) root = root.getCause();
        log("cause " + root.getClass().getName());
    }
    private static void counters() {
        if (!Boolean.getBoolean("fastdfucodecs.diagnostics")) return;
        try { log("stats " + Class.forName("dev.fastdfu.Stats").getMethod("summary").invoke(null)); }
        catch (ReflectiveOperationException e) { log("diagnostics " + e.getClass().getSimpleName()); }
    }
    private static void hooks() {
        if (MEASURE && !Boolean.getBoolean("atmtiming.menuOnly")) {
            // Only in disposable copies, after "done". This is the same client
            // collection counted at ready and reload_client, sorted for comparison.
            try {
                var ids=Minecraft.getInstance().level.getRecipeManager().getRecipes().stream()
                        .map(r -> r.id().toString()).sorted().toList();
                Files.write(Path.of("recipe-ids.txt"),ids,StandardOpenOption.CREATE_NEW);
                log("recipe_ids count="+ids.size());
            } catch (java.io.IOException | RuntimeException e) {
                log("inventory_error "+e.getClass().getName());
            }
            log(AtmMetrics.recipeCheck());
        }
        if (MEASURE && Boolean.getBoolean("atmtiming.checkModelSet")) log("model_set " + AtmModelCheck.verifySet());
        if (Boolean.getBoolean("atmtiming.checkModels")) log("model " + AtmModelCheck.verify());
        if (Boolean.getBoolean("atmtiming.checkMerry")) log("merry " + AtmMerryCheck.verify());
        // Inspect only after the timed portion. Never initiate station loading or network calls.
        try {
            var c = Class.forName("dev.fastdfu.VoxelCache", false, AtmProbe.class.getClassLoader());
            log("cache " + c.getMethod("report").invoke(null));
        } catch (ClassNotFoundException olderVersion) {
            log("cache absent");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
        for (String[] site : new String[][] {
                {"net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape", "fastdfu$join"},
                {"net.minecraft.server.packs.resources.Resource", "fastdfu$openJson"},
                {"net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener", "fastdfu$readJson"},
                {"net.minecraft.resources.RegistryDataLoader", "fastdfu$readJson"},
                {"net.minecraft.tags.TagLoader", "fastdfu$readJson"},
                {"net.minecraft.world.level.block.SupportType$2", "fastdfu$missing"},
                {"net.minecraft.world.level.block.SupportType$3", "fastdfu$missing"},
                {"earth.terrarium.adastra.common.utils.radio.StationLoader", "fastdfu$loadStations"}}) {
            try {
                var type = Class.forName(site[0], false, AtmProbe.class.getClassLoader());
                boolean present = java.util.Arrays.stream(type.getDeclaredMethods()).anyMatch(m -> m.getName().equals(site[1]));
                log("hook " + type.getSimpleName() + " " + site[1] + "=" + present);
            } catch (ReflectiveOperationException | LinkageError ex) { log("hook unavailable " + site[0]); }
        }
    }
    private void recipes(RecipesUpdatedEvent e) { log("recipe_update packet=" + (++packets)); }
    private boolean jeiReady() {
        try {
            return ((Optional<?>) Class.forName("mezz.jei.common.Internal").getMethod("getOptionalJeiRuntime").invoke(null)).isPresent();
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    private void tick(ClientTickEvent.Post tick) {
        Minecraft mc = Minecraft.getInstance();
        if (phase < 0) return;
        String active = mc.screen == null ? "none" : mc.screen.getClass().getName();
        if (!screen.equals(active)) { screen = active; log("screen " + active); }
        if (failure != null) {
            trace(failure);
            log("failed " + failure.getClass().getName());
            phase = -1; mc.stop(); return;
        }
        if (!mc.isGameLoadFinished() || mc.getOverlay() != null) return;
        long now = System.nanoTime();
        if (phase == 0) {
            if (!(mc.screen instanceof TitleScreen) || mc.level != null) return;
            log("menu"); menu = now; phase = 1; counters(); return;
        }
        if (phase == 1) {
            if (now - menu < 3_000_000_000L || !(mc.screen instanceof TitleScreen)) return;
            if (Boolean.getBoolean("atmtiming.menuOnly")) { phase = -1; log("menu_only"); hooks(); mc.stop(); return; }
            phase = 2;
            log("open");
            open = System.nanoTime();
            mc.createWorldOpenFlows().openWorld("benchmark", () -> failure = new IllegalStateException("world cancelled"));
            return;
        }
        var server = mc.getSingleplayerServer();
        if (server == null || mc.level == null || mc.player == null) return;
        if (!worldFrame) { worldFrame = true; log("world_present ms=" + ms(now - open)); }
        if (phase == 2) {
            if (mc.screen != null || mc.player.tickCount < 1 || packets < 1 || !jeiReady()) return;
            log("ready ms=" + ms(now - open) + " recipes=" + mc.level.getRecipeManager().getRecipes().size());
            counters(); last = now; phase = 3; return;
        }
        if (phase == 3) {
            if (now - last < (iteration == 0 ? 20_000_000_000L : 5_000_000_000L)) return;
            if (iteration >= ROUNDS) {
                phase = -1; log("done"); hooks(); mc.stop(); return;
            }
            phase = 4; iteration++; before = packets; end = 0L;
            log("reload_request round=" + iteration);
            server.execute(() -> {
                try {
                    var packs = server.getPackRepository();
                    start = System.nanoTime();
                    packs.reload();
                    server.reloadResources(packs.getSelectedIds()).whenComplete((ignored, thrown) -> {
                        if (thrown != null) { failure = thrown; return; }
                        long finished = System.nanoTime();
                        log("reload_server round=" + iteration + " ms=" + ms(finished - start)
                                + " recipes=" + server.getRecipeManager().getRecipes().size());
                        end = finished;
                    });
                } catch (Throwable thrown) { failure = thrown; }
            });
            return;
        }
        if (phase == 4 && end != 0 && packets > before && mc.screen == null && jeiReady()) {
            log("reload_client round=" + iteration + " ms=" + ms(now - start)
                    + " recipes=" + mc.level.getRecipeManager().getRecipes().size());
            counters(); phase = 3; last = now;
        }
    }
}

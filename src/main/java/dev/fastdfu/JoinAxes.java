package dev.fastdfu;

/** Per-call coordinates. Never holds shapes, a class loader or any game data after a join. */
public final class JoinAxes {
    private final int[] offsets;
    private int previous, next;
    public JoinAxes(int count) { offsets = new int[2 * count]; }
    public static boolean supported(Object merger) {
        if (merger == null || merger.getClass().getClassLoader() != JoinAxes.class.getClassLoader()) return false;
        return switch (merger.getClass().getName()) {
            case "net.minecraft.world.phys.shapes.IndirectMerger",
                 "net.minecraft.world.phys.shapes.IdenticalMerger",
                 "net.minecraft.world.phys.shapes.DiscreteCubeMerger",
                 "net.caffeinemc.mods.lithium.common.shapes.pairs.LithiumDoublePairList" -> true;
            default -> false;
        };
    }
    public static boolean identical(Object merger) {
        return merger.getClass().getName().equals("net.minecraft.world.phys.shapes.IdenticalMerger");
    }
    public static boolean plainList(Object list) {
        if (list == null) return false;
        String name = list.getClass().getName();
        return name.equals("net.minecraft.world.phys.shapes.CubePointRange")
                || name.equals("it.unimi.dsi.fastutil.doubles.DoubleArrayList");
    }
    public boolean accept(int first, int second, int index) {
        if (index != (next - previous) / 2 || next >= offsets.length) return false;
        offsets[next++] = first;
        offsets[next++] = second;
        return true;
    }
    public boolean complete(int cells) {
        if (cells != (next - previous) / 2) return false;
        previous = next;
        return true;
    }
    public int[] offsets() { return offsets; }
    public static void hit() { Stats.JOIN_OR.hit(); }
}

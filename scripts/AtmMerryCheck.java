package fastdfuprobe.atm;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import java.io.*;
import java.lang.reflect.Field;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.core.Direction.Axis;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Optional client diagnostic. Call once after reaching the menu, outside all timed launches.
 * Compare the digest, map counts and alias counts in two otherwise identical ATM10 copies.
 * Reads the generated maps, without invoking the generators again or changing live shapes.
 */
public final class AtmMerryCheck {
    private static final String PREFIX = "com.mamailes.merrymaking.block.";
    private static final String MENORAH = PREFIX + "deco.hanukkah.MenorahBlock";
    private static final String KINARA = PREFIX + "deco.kwanzaa.KinaraBlock";
    private static final String MKEKA = PREFIX + "deco.kwanzaa.MkekaWithKinaraBlock";
    private static final String MANTEL = PREFIX + "mantel.MantelBlock";
    private static final Map<String, Integer> EXPECTED = Map.of(MENORAH, 1, KINARA, 1, MKEKA, 1, MANTEL, 15);
    private static final Axis[] AXES = Axis.values();

    private final Field gridField = lookupGrid();
    private final Set<Object> shapes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Object> grids = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Object, VoxelShape> mutableLists = new IdentityHashMap<>();
    private int maps, entries, boxes, sharedAxes, orderChanges;
    private long cells;

    private static Field lookupGrid() {
        try {
            Field f = VoxelShape.class.getDeclaredField("shape");
            return f.trySetAccessible() ? f : null;
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            return null;
        }
    }

    private static <T extends Comparable<T>> String label(BlockState state, Property<T> key) {
        return key.getName() + "=" + key.getName(state.getValue(key));
    }

    private static String stateKey(BlockState state) {
        return String.join(",", state.getProperties().stream().map(k -> label(state, k)).sorted().toList());
    }

    private void geometry(DataOutputStream out, VoxelShape shape) throws IOException, IllegalAccessException {
        entries++;
        shapes.add(shape);
        out.writeUTF(shape.getClass().getName());
        for (Axis axis : AXES) {
            var list = shape.getCoords(axis);
            if (list instanceof DoubleArrayList doubles) {
                VoxelShape owner = mutableLists.putIfAbsent(doubles.elements(), shape);
                if (owner != null && owner != shape) sharedAxes++;
            }
            out.writeInt(list.size());
            for (int i = 0; i < list.size(); i++) out.writeLong(Double.doubleToRawLongBits(list.getDouble(i)));
            out.writeLong(Double.doubleToRawLongBits(shape.min(axis)));
            out.writeLong(Double.doubleToRawLongBits(shape.max(axis)));
        }
        if (gridField == null) {
            // The public decomposition still covers the full geometry on closed modules.
            var parts = shape.toAabbs();
            boxes += parts.size();
            out.writeInt(parts.size());
            for (var box : parts) {
                out.writeDouble(box.minX); out.writeDouble(box.minY); out.writeDouble(box.minZ);
                out.writeDouble(box.maxX); out.writeDouble(box.maxY); out.writeDouble(box.maxZ);
            }
            return;
        }
        var grid = (DiscreteVoxelShape) gridField.get(shape);
        grids.add(grid);
        for (Axis axis : AXES) {
            out.writeInt(grid.getSize(axis));
            out.writeInt(grid.firstFull(axis));
            out.writeInt(grid.lastFull(axis));
        }
        int nx = grid.getXSize(), ny = grid.getYSize(), nz = grid.getZSize();
        cells += (long) nx * ny * nz;
        int word = 0, pending = 0;
        for (int x = 0; x < nx; x++) for (int y = 0; y < ny; y++) for (int z = 0; z < nz; z++) {
            if (grid.isFull(x, y, z)) word |= 1 << pending;
            if (++pending == 32) {
                out.writeInt(word);
                word = pending = 0;
            }
        }
        if (pending != 0) out.writeInt(word);
    }

    private void inspect(DataOutputStream out, String id, Block block) throws ReflectiveOperationException, IOException {
        String type = block.getClass().getName();
        String[] suffixes;
        if (type.equals(MANTEL)) suffixes = new String[]{"TL", "TR", "TC", "BL", "BR"};
        else {
            suffixes = new String[type.equals(MENORAH) ? 10 : 8];
            for (int i = 0; i < suffixes.length; i++) suffixes[i] = Integer.toString(i);
        }
        out.writeUTF(id);
        var states = block.getStateDefinition().getPossibleStates();
        var sorted = new TreeMap<String, BlockState>();
        for (var state : states) {
            if (sorted.put(stateKey(state), state) != null) throw new IllegalStateException("Ambiguous state " + id);
        }
        for (String suffix : suffixes) {
            String name = "SHAPES_" + suffix;
            var map = (Map<?, ?>) block.getClass().getField(name).get(block);
            if (map.isEmpty() || map.size() != states.size())
                throw new IllegalStateException("Missing states in " + id + "." + name);
            maps++;
            var iterator = map.keySet().iterator();
            for (var state : states) if (iterator.next() != state) orderChanges++;
            out.writeUTF(name);
            out.writeInt(map.size());
            for (var item : sorted.entrySet()) {
                if (!(map.get(item.getValue()) instanceof VoxelShape shape))
                    throw new IllegalStateException("Missing shape in " + id + "." + name);
                out.writeUTF(item.getKey());
                geometry(out, shape);
            }
        }
    }

    private String run() throws Exception {
        var blocks = new TreeMap<String, Block>();
        var counts = new HashMap<String, Integer>();
        for (Block block : BuiltInRegistries.BLOCK) {
            String name = block.getClass().getName();
            if (!EXPECTED.containsKey(name)) continue;
            counts.merge(name, 1, Integer::sum);
            blocks.put(BuiltInRegistries.BLOCK.getKey(block).toString(), block);
        }
        if (!counts.equals(EXPECTED)) throw new IllegalStateException("Unexpected block counts " + counts);
        var digest = MessageDigest.getInstance("SHA-256");
        try (var out = new DataOutputStream(new BufferedOutputStream(
                new DigestOutputStream(OutputStream.nullOutputStream(), digest), 32768))) {
            out.writeBoolean(gridField != null);
            for (var item : blocks.entrySet()) inspect(out, item.getKey(), item.getValue());
        }
        return "blocks=" + blocks.size() + " maps=" + maps + " entries=" + entries
                + " orderChanges=" + orderChanges + " sharedShapes=" + (entries - shapes.size())
                + " sharedAxisArrays=" + sharedAxes
                + (gridField != null ? " sharedGrids=" + (entries - grids.size()) + " cells=" + cells : " boxes=" + boxes)
                + " sha256=" + HexFormat.of().formatHex(digest.digest());
    }

    public static String verify() {
        try {
            return new AtmMerryCheck().run();
        } catch (Exception failure) {
            throw new IllegalStateException("ATM10 Merry Making geometry verification failed", failure);
        }
    }
}

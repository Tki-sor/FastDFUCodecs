package net.minecraft.world.phys.shapes;

import java.util.BitSet;
import dev.fastdfu.JoinAxes;
import dev.fastdfu.Options;
import dev.fastdfu.VoxelCache;
import dev.fastdfu.GridRuns;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Direction.Axis;

// Compile-only descriptors. No game classes from this source set are on the runtime class path.
interface IndexMerger {
    interface IndexConsumer { boolean merge(int a, int b, int result); }
    boolean forMergedIndexes(IndexConsumer consumer);
    it.unimi.dsi.fastutil.doubles.DoubleList getList();
}
interface BooleanOp { BooleanOp OR = null; }
abstract class DiscreteVoxelShape {
    protected int xSize, ySize, zSize;
    abstract int getXSize();
    abstract int getYSize();
    abstract int getZSize();
    abstract boolean isFullWide(int x, int y, int z);
}
abstract class VoxelShape {
    protected DiscreteVoxelShape shape;
    public abstract DoubleList getCoords(Axis axis);
}
class ArrayVoxelShape extends VoxelShape {
    ArrayVoxelShape(DiscreteVoxelShape shape, DoubleList x, DoubleList y, DoubleList z) {}
    public native DoubleList getCoords(Axis axis);
}
class CubeVoxelShape extends VoxelShape {
    CubeVoxelShape(DiscreteVoxelShape shape) {}
    public native DoubleList getCoords(Axis axis);
}
class BitSetDiscreteVoxelShape extends DiscreteVoxelShape {
    BitSetDiscreteVoxelShape(DiscreteVoxelShape source) {}
    native int getXSize();
    native int getYSize();
    native int getZSize();
    native boolean isFullWide(int x, int y, int z);
    private BitSet storage;
    protected native int getIndex(int x, int y, int z);

    // Called only in verified local shape batches. Preserve independent grids, coordinates
    // and lazy face caches. Other implementations must run the original combiner.
    public static Object fastdfu$copyGrid(Object value) {
        if (!(value instanceof VoxelShape v) || v.shape == null
                || v.shape.getClass() != BitSetDiscreteVoxelShape.class) return null;
        BitSet bits = ((BitSetDiscreteVoxelShape) v.shape).storage;
        if (bits == null || bits.getClass() != BitSet.class) return null;
        if (v.getClass() == CubeVoxelShape.class)
            return new CubeVoxelShape(new BitSetDiscreteVoxelShape(v.shape));
        if (v.getClass() != ArrayVoxelShape.class) return null;
        DoubleList x=v.getCoords(Axis.X), y=v.getCoords(Axis.Y), z=v.getCoords(Axis.Z);
        if (x.getClass()!=DoubleArrayList.class || y.getClass()!=DoubleArrayList.class
                || z.getClass()!=DoubleArrayList.class) return null;
        return new ArrayVoxelShape(new BitSetDiscreteVoxelShape(v.shape),
                DoubleArrayList.wrap(x.toDoubleArray()), DoubleArrayList.wrap(y.toDoubleArray()),
                DoubleArrayList.wrap(z.toDoubleArray()));
    }

    // Preserve the original
    // allocation, sentinel bounds and final assignments in join(), even for empty results.
    private static boolean fastdfu$join(IndexMerger mx, IndexMerger my, IndexMerger mz, BooleanOp op,
                                        DiscreteVoxelShape a, DiscreteVoxelShape b,
                                        BitSetDiscreteVoxelShape result, int[] bounds) {
        if (op != BooleanOp.OR || a == null || b == null || a.getClass() != BitSetDiscreteVoxelShape.class
                || b.getClass() != BitSetDiscreteVoxelShape.class) return false;
        // Another mod can change the constructor without changing the field.
        // BitSet subclasses can distinguish range writes from single bits.
        BitSet left = ((BitSetDiscreteVoxelShape) a).storage;
        BitSet right = ((BitSetDiscreteVoxelShape) b).storage;
        BitSet out = result.storage;
        if (left == null || right == null || out == null || left.getClass() != BitSet.class
                || right.getClass() != BitSet.class || out.getClass() != BitSet.class
                || out == left || out == right || !out.isEmpty()) return false;
        int nx = result.getXSize(), ny = result.getYSize(), nz = result.getZSize();
        if (nx <= 0 || ny <= 0 || nz <= 0 || nx > 512 || ny > 512 || nz > 512 || nx * ny < 4
                || !JoinAxes.supported(mx) || !JoinAxes.supported(my) || !JoinAxes.supported(mz)) return false;
        // IdenticalMerger keeps the caller's list and asks for its size on each visit.
        if ((JoinAxes.identical(mx) && !JoinAxes.plainList(mx.getList()))
                || (JoinAxes.identical(my) && !JoinAxes.plainList(my.getList()))
                || (JoinAxes.identical(mz) && !JoinAxes.plainList(mz.getList()))) return false;
        var axes = new JoinAxes(nx + ny + nz);
        IndexMerger.IndexConsumer collect = axes::accept;
        if (!mx.forMergedIndexes(collect) || !axes.complete(nx)
                || !my.forMergedIndexes(collect) || !axes.complete(ny)
                || !mz.forMergedIndexes(collect) || !axes.complete(nz)) return false;
        int[] map = axes.offsets();
        VoxelCache.Query query = null;
        // JoinPatch verifies the full read layout before inserting this method.
        if (Options.VOXEL_CACHE && nx * ny * nz >= VoxelCache.MIN_CELLS) {
            int sx=a.getXSize(), sy=a.getYSize(), sz=a.getZSize();
            int tx=b.getXSize(), ty=b.getYSize(), tz=b.getZSize();
            if (sx!=a.xSize || sy!=a.ySize || sz!=a.zSize
                    || tx!=b.xSize || ty!=b.ySize || tz!=b.zSize
                    || nx!=result.xSize || ny!=result.ySize || nz!=result.zSize) return false;
            query = VoxelCache.query(nx, ny, nz, map, sx, sy, sz, left, tx, ty, tz, right, result.storage);
            if (query != null && query.restore(result.storage, bounds)) {
                JoinAxes.hit();
                return true;
            }
            if (query != null && Options.GRID_RUNS && tx==1 && ty==1 && tz==1
                    && GridRuns.addUnit(nx, ny, nz, map, sx, sy, sz, left, tx, ty, tz, right, result.storage, bounds)) {
                dev.fastdfu.Stats.GRID_RUNS.hit();
                query.store(result.storage, bounds);
                JoinAxes.hit();
                return true;
            }
        }
        int baseZ = (nx + ny) * 2;
        for (int x = 0; x < nx; x++) {
            int ax = map[2 * x], bx = map[2 * x + 1];
            for (int y = 0; y < ny; y++) {
                int py = (nx + y) * 2;
                int ay = map[py], by = map[py + 1];
                int first = -1, last = -1, start = -1;
                for (int z = 0; z < nz; z++) {
                    int pz = baseZ + 2 * z;
                    // Non-short-circuit OR preserves both reads, including out-of-range cells.
                    boolean filled = a.isFullWide(ax, ay, map[pz]) | b.isFullWide(bx, by, map[pz + 1]);
                    if (filled) {
                        if (first < 0) first = z;
                        if (start < 0) start = z;
                        last = z;
                    } else if (start >= 0) {
                        result.storage.set(result.getIndex(x, y, start), result.getIndex(x, y, z));
                        start = -1;
                    }
                }
                if (first < 0) continue;
                if (start >= 0) result.storage.set(result.getIndex(x, y, start), result.getIndex(x, y, nz));
                bounds[0] = Math.min(bounds[0], x);
                bounds[1] = Math.min(bounds[1], y);
                bounds[2] = Math.min(bounds[2], first);
                bounds[3] = Math.max(bounds[3], x);
                bounds[4] = Math.max(bounds[4], y);
                bounds[5] = Math.max(bounds[5], last);
            }
        }
        if (query != null) query.store(result.storage, bounds);
        JoinAxes.hit();
        return true;
    }
}

package dev.fastdfu;

/** Read-only accessors added to the two audited vanilla face implementations.
 * No world, shape, or answer is cached. Every query reads the current voxel bits. */
public interface SupportGrid {
    Object fastdfu$base();
    Object fastdfu$bits();
    int fastdfu$x();
    int fastdfu$y();
    int fastdfu$z();
    boolean fastdfu$empty();
    boolean fastdfu$full(int x, int y, int z);

    private static boolean exact(Object object, String named, String mapped) {
        if (object == null) return false;
        Class<?> type = object.getClass();
        if (type.getClassLoader() != SupportGrid.class.getClassLoader()) return false;
        String name = type.getName();
        return name.equals(named) || name.equals(mapped);
    }

    private static boolean uniform(SupportGrid face) {
        Object base = face.fastdfu$base();
        if (!(base instanceof SupportGrid cube)
                || !exact(base, "net.minecraft.world.phys.shapes.CubeVoxelShape", "net.minecraft.class_249")
                || !exact(cube.fastdfu$bits(), "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape", "net.minecraft.class_244"))
            return false;
        return base == face || (exact(face, "net.minecraft.world.phys.shapes.SliceShape", "net.minecraft.class_263")
                && exact(face.fastdfu$bits(), "net.minecraft.world.phys.shapes.SubShape", "net.minecraft.class_262"));
    }

    private static boolean supportedSize(int n) {
        return n >= 1 && n <= 8 && (n & (n - 1)) == 0;
    }

    /** Result of ONLY_SECOND(face, support). Negative requests the original join. */
    static int missing(Object face, Object block, Object empty, boolean rigid) {
        if (face == block || face == empty) {
            Stats.SUPPORT_GRID.hit();
            return face == block ? 0 : 1;
        }
        if (face instanceof SupportGrid grid && uniform(grid)) {
            int nx = grid.fastdfu$x(), ny = grid.fastdfu$y(), nz = grid.fastdfu$z();
            if (supportedSize(nx) && supportedSize(ny) && supportedSize(nz)) {
                Stats.SUPPORT_GRID.hit();
                // In particular an out-of-range slice has a size but no occupied cells.
                if (grid.fastdfu$empty()) return 1;
                return covers(grid, nx, ny, nz, rigid) ? 0 : 1;
            }
        }
        Stats.SUPPORT_FALLBACK.hit();
        return -1;
    }

    static boolean covers(SupportGrid grid, int nx, int ny, int nz, boolean rigid) {
        // All boundaries are exact binary fractions. Require every voxel with a
        // positive-volume intersection. Merely touching a boundary does not count.
        if (rigid) {
            // The outer 2/16 rim intersects just the edge cells for these grid sizes.
            for (int x = 0; x < nx; x++) for (int z = 0; z < nz; z++) {
                if (x != 0 && x != nx - 1 && z != 0 && z != nz - 1) continue;
                for (int y = 0; y < ny; y++) if (!grid.fastdfu$full(x, y, z)) return false;
            }
        } else {
            // The center column occupies [7,9] x [0,10] x [7,9] in sixteenths.
            for (int x = 7 * nx / 16; x <= (9 * nx - 1) / 16; x++)
                for (int z = 7 * nz / 16; z <= (9 * nz - 1) / 16; z++)
                    for (int y = 0; y <= (10 * ny - 1) / 16; y++)
                        if (!grid.fastdfu$full(x, y, z)) return false;
        }
        return true;
    }
}

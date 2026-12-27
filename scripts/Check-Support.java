package net.minecraft.world.phys.shapes;

import dev.fastdfu.SupportGrid;
import net.minecraft.core.Direction;

import java.util.Random;

/**
 * Offline geometry test against the named Minecraft 1.21.1 classes. Requires the
 * local NeoForge GameTest classpath, without starting a game or a mod loader.
 * Reproduce from the repository root with JDK 21 and PowerShell:
 *
 * $game = 'game-tests/build/1.21.1-neoforge/moddev'
 * $cp = @("$game/artifacts/neoforge-21.1.238.jar", (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
 * $out = 'build/support-check'
 * $source = 'src/main/java/dev/fastdfu'
 * javac -proc:none -cp $cp -d $out scripts/Check-Support.java "$source/Options.java" "$source/Stats.java" "$source/SupportGrid.java"
 * java -Xmx192m -cp "$out;$cp" net.minecraft.world.phys.shapes.CheckSupport
 */
class CheckSupport {
    private static final int SEED = 257;
    private static final int TRIALS = 80;
    private static final VoxelShape CENTER = Shapes.box(7 / 16.0, 0, 7 / 16.0, 9 / 16.0, 10 / 16.0, 9 / 16.0);
    private static final VoxelShape RIGID = Shapes.join(Shapes.block(),
            Shapes.box(2 / 16.0, 0, 2 / 16.0, 14 / 16.0, 1, 14 / 16.0), BooleanOp.ONLY_FIRST);
    private static int faces, slices, centerYes, rigidYes;

    // Supply the same read-only bit access used by the adapter, including SubShape offsets.
    private record Grid(DiscreteVoxelShape bits) implements SupportGrid {
        public Object fastdfu$base() { throw new AssertionError("unexpected base lookup in covers"); }
        public Object fastdfu$bits() { return bits; }
        public boolean fastdfu$empty() { return bits.isEmpty(); }
        public int fastdfu$x() { return bits.getXSize(); }
        public int fastdfu$y() { return bits.getYSize(); }
        public int fastdfu$z() { return bits.getZSize(); }
        public boolean fastdfu$full(int x, int y, int z) { return bits.isFull(x, y, z); }
    }

    private static void check(VoxelShape shape, Direction direction) {
        Grid grid = new Grid(shape.shape);
        int nx = grid.fastdfu$x(), ny = grid.fastdfu$y(), nz = grid.fastdfu$z();
        boolean center = SupportGrid.covers(grid, nx, ny, nz, false);
        boolean rigid = SupportGrid.covers(grid, nx, ny, nz, true);
        boolean expectedCenter = !Shapes.joinIsNotEmpty(shape, CENTER, BooleanOp.ONLY_SECOND);
        boolean expectedRigid = !Shapes.joinIsNotEmpty(shape, RIGID, BooleanOp.ONLY_SECOND);
        if (center != expectedCenter || rigid != expectedRigid) {
            throw new AssertionError("case=" + faces + " grid=" + nx + "x" + ny + "x" + nz
                    + " direction=" + direction + " center=" + center + "/" + expectedCenter
                    + " rigid=" + rigid + "/" + expectedRigid);
        }
        faces++;
        if (shape.getClass() == SliceShape.class) slices++;
        if (center) centerYes++;
        if (rigid) rigidYes++;
    }

    public static void main(String[] args) {
        var random = new Random(SEED);
        int grids = 0;
        for (int nx = 1; nx <= 8; nx *= 2) for (int ny = 1; ny <= 8; ny *= 2) for (int nz = 1; nz <= 8; nz *= 2) {
            for (int trial = 0; trial < TRIALS; trial++) {
                var bits = new BitSetDiscreteVoxelShape(nx, ny, nz);
                // Sweep fill probabilities from zero through one, with both endpoints guaranteed.
                for (int x = 0; x < nx; x++) for (int y = 0; y < ny; y++) for (int z = 0; z < nz; z++) {
                    if (random.nextInt(TRIALS - 1) < trial) bits.fill(x, y, z);
                }
                var cube = new CubeVoxelShape(bits);
                check(cube, null);
                for (Direction direction : Direction.values()) check(cube.getFaceShape(direction), direction);
                grids++;
            }
        }
        if (faces != 7 * grids || slices == 0 || centerYes == 0 || rigidYes == 0
                || centerYes == faces || rigidYes == faces) throw new AssertionError("incomplete geometry coverage");
        System.out.println("Minecraft 1.21.1 NeoForge 21.1.238 offline geometry  Java " + Runtime.version());
        System.out.println("SupportGrid.covers vs Shapes.joinIsNotEmpty with BooleanOp.ONLY_SECOND");
        System.out.println("seed=" + SEED + " axes=1,2,4,8 combinations=64 trials_per_grid_size=" + TRIALS);
        System.out.println("cubes=" + grids + " directional_faces=" + (faces - grids) + " slice_shapes=" + slices);
        System.out.println("center_true=" + centerYes + " rigid_true=" + rigidYes + " checks=" + (2 * faces)
                + " mismatches=0");
    }
}

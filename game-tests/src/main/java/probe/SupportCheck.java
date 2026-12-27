package probe;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Locale;

/** Compare both direct support queries and the face table populated by initCache. */
final class SupportCheck {
    private static final VoxelShape CENTER = Block.box(7, 0, 7, 9, 10, 9);
    private static final VoxelShape RIGID = Shapes.join(Shapes.block(),
            Block.box(2, 0, 2, 14, 16, 14), BooleanOp.ONLY_FIRST);

    static void run() {
        var level = EmptyBlockGetter.INSTANCE;
        Direction[] directions = Direction.values();
        SupportType[] types = {SupportType.FULL, SupportType.CENTER, SupportType.RIGID};
        int[] supported = new int[types.length];
        int states = 0, dynamic = 0, faces = 0, cubes = 0, empty = 0;
        long digest = 0xcbf29ce484222325L;
        for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
            // Dynamic blocks do not build a face table and can require a live level.
            if (state.getBlock().hasDynamicShape()) {
                dynamic++;
                continue;
            }
            states++;
            VoxelShape support = state.getBlockSupportShape(level, BlockPos.ZERO);
            for (Direction direction : directions) {
                VoxelShape face = support.getFaceShape(direction);
                faces++;
                if (face == Shapes.block()) cubes++;
                if (face == Shapes.empty()) empty++;
                for (int i = 0; i < types.length; i++) {
                    SupportType type = types[i];
                    // Derive the reference from geometry without querying Block's full-shape cache.
                    boolean expected = switch (type) {
                        case FULL -> !Shapes.joinIsNotEmpty(Shapes.block(), face, BooleanOp.NOT_SAME);
                        case CENTER -> !Shapes.joinIsNotEmpty(face, CENTER, BooleanOp.ONLY_SECOND);
                        case RIGID -> !Shapes.joinIsNotEmpty(face, RIGID, BooleanOp.ONLY_SECOND);
                    };
                    boolean direct = type.isSupporting(state, level, BlockPos.ZERO, direction);
                    boolean cached = state.isFaceSturdy(level, BlockPos.ZERO, direction, type);
                    if (direct != expected || cached != expected) {
                        throw new AssertionError("support " + state + " " + direction + " " + type
                                + " expected=" + expected + " direct=" + direct + " cached=" + cached);
                    }
                    if (expected) supported[i]++;
                    digest = (digest ^ (expected ? 1L : 0L)) * 0x100000001b3L;
                }
            }
        }
        if (directions.length != 6 || cubes == 0 || empty == 0 || cubes + empty >= faces) {
            throw new AssertionError("incomplete block support coverage");
        }
        System.out.printf(Locale.ROOT, "[probe] support passed states=%d dynamic_skipped=%d faces=%d "
                        + "cube=%d empty=%d other=%d checks=%d full=%d center=%d rigid=%d digest=%016x%n",
                states, dynamic, faces, cubes, empty, faces - cubes - empty, faces * types.length,
                supported[0], supported[1], supported[2], digest);
    }
}

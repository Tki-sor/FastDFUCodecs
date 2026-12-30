import dev.fastdfu.GridRuns;
import dev.fastdfu.VoxelCache;
import java.util.Arrays;
import java.util.BitSet;

/** Isolated negative test of the lookup-to-store ownership assumption. Use a fresh disposable directory. */
public final class CheckBorrowedGrid {
    private static int[] limits() {
        return new int[]{Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE,
                Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE};
    }
    private static void solve(int[] map, BitSet a, BitSet b, BitSet result, int[] bounds) {
        if (!GridRuns.addUnit(8,8,16,map,8,8,16,a,1,1,1,b,result,bounds))
            throw new AssertionError("Fixture should be eligible");
    }
    public static void main(String[] args) {
        int[] map = new int[2*(8+8+16)];
        for (int i=0; i<32; i++) {
            map[2*i] = i<16 ? i%8 : i-16;
            map[2*i+1] = i<7 ? -1 : 0;
        }
        var left = new BitSet();
        var unit = new BitSet();
        left.set(0);
        unit.set(0);
        var out = new BitSet();
        int[] bounds = limits();
        var key = VoxelCache.query(8,8,16,map,8,8,16,left,1,1,1,unit,out);
        if (key == null || key.restore(out,bounds)) throw new AssertionError("Requires cold, enabled cache");
        int hash = left.hashCode();
        solve(map,left,unit,out,bounds);
        // Model a writer between computation and admission. No concurrent test scheduling is needed.
        left.clear(0);
        left.set(32);
        if (left.hashCode() != hash) throw new AssertionError("Expected BitSet hash collision");
        key.store(out,bounds);

        var expected = new BitSet();
        var expectedBounds = limits();
        solve(map,left,unit,expected,expectedBounds);
        if (out.equals(expected) || !Arrays.equals(bounds,expectedBounds)) throw new AssertionError("Bad fixture");
        var restored = new BitSet();
        int[] got = limits();
        var fresh = VoxelCache.query(8,8,16,map,8,8,16,left,1,1,1,unit,restored);
        if (fresh == null) throw new AssertionError("Cache unexpectedly disabled");
        boolean hit = fresh.restore(restored,got);
        if (hit && (!restored.equals(expected) || !Arrays.equals(got,expectedBounds)))
            throw new AssertionError("A pre-mutation result was admitted under the post-mutation key");
        if (hit) throw new AssertionError("A changed input was admitted");
        fresh.store(expected,expectedBounds);

        // A different key should be able to borrow both private bitmaps from that
        // entry, but neither a changed input nor an axis hash collision may publish.
        int[] adjacent=map.clone();
        adjacent[1]=0;
        var pending=VoxelCache.query(8,8,16,adjacent,8,8,16,left,1,1,1,unit,new BitSet());
        if (pending.restore(new BitSet(),limits())) throw new AssertionError("Unexpected neighbor hit");
        var second = new BitSet();
        var limits2=limits();
        solve(adjacent,left,unit,second,limits2);
        left.clear(32);
        left.set(0);
        pending.store(second,limits2);
        var altered=VoxelCache.query(8,8,16,adjacent,8,8,16,left,1,1,1,unit,new BitSet());
        if (altered.restore(new BitSet(),limits())) throw new AssertionError("Stale pooled key");
        var third = new BitSet();
        var limits3=limits();
        solve(adjacent,left,unit,third,limits3);
        int axisHash=Arrays.hashCode(adjacent);
        adjacent[1]--;
        adjacent[2]+=31;
        if (Arrays.hashCode(adjacent)!=axisHash) throw new AssertionError("Expected axes hash collision");
        altered.store(third,limits3);
        var axes=VoxelCache.query(8,8,16,adjacent,8,8,16,left,1,1,1,unit,new BitSet());
        if (axes.restore(new BitSet(),limits())) throw new AssertionError("Stale axis map");

        left.clear(0);
        left.set(32);
        var control=VoxelCache.query(8,8,16,map,8,8,16,left,1,1,1,unit,new BitSet());
        if (!control.restore(restored,got) || !restored.equals(expected) || !Arrays.equals(got,expectedBounds))
            throw new AssertionError("Private snapshots changed");
        System.out.println("Rejected input collisions on fresh and pooled bitmaps and on the axis map");
    }
}

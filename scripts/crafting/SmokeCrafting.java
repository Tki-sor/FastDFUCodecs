package fastdfuprobe.atm;

import java.io.*;
import java.util.*;

/** Small offline fixture. Never uses the game or an existing client trace. */
public final class SmokeCrafting {
    private static final String IDS = "712ff20ad82024d6052992a2976178d87316d6b5e592ba1e8e38ea22bc74c78a";
    private static final String FIRST = "833c9a4d22871bc5325874cea49257cd208d14fcb5546ff482bf49e65e29c37b";
    private static final String SECOND = "eaaa57640d7569f2254e35c7c78d81748cbd7c3a6f4d65fc9c60f4049227bab0";
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    private static byte[] sample(boolean candidate, boolean reverse, boolean duplicate) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var t = CraftingTrace.start(bytes)) {
            t.records(List.of("a:r", "b:s", "b:s"));
            t.row("INPUT");
            var first = candidate ? List.of("a:r","b:s","b:s","b:s") : List.of("a:r","b:s","b:s");
            var second = candidate ? List.of("a:r") : List.of("b:s");
            if (reverse) t.item("b:second", second);
            t.item("a:first", first);
            if (!reverse || duplicate) t.item("b:second", second);
            t.row("OUTPUT");
            t.item("c:third", candidate ? Collections.nCopies(3, "x:missing") : List.of("x:missing"));
            t.finish();
        }
        return bytes.toByteArray();
    }
    private static void reject(byte[] data) throws Exception {
        try { CompareCrafting.read(new ByteArrayInputStream(data)); throw new AssertionError("Expected rejection"); }
        catch (IOException ok) { }
    }

    public static void main(String[] args) throws Exception {
        var base = sample(false,true,false);
        var a = CompareCrafting.read(new ByteArrayInputStream(base));
        var b = CompareCrafting.read(new ByteArrayInputStream(sample(true,false,false)));
        var a2 = CompareCrafting.read(new ByteArrayInputStream(sample(false,false,false)));
        var summary = "1 inventory craftingRecipes=3 craftingIds=" + IDS + " craftingLinks=";
        CompareCrafting.verify(a, summary + "5 craftingIndex=" + FIRST);
        CompareCrafting.verify(b, summary + "8 craftingIndex=" + SECOND);
        try { CompareCrafting.verify(b, summary + "8 craftingIndex=" + FIRST); throw new AssertionError("Bad digest"); }
        catch (IOException ok) { }
        check(a.summary().equals(a2.summary()));
        var same = CompareCrafting.compare(a, a2, Writer.nullWriter(), Writer.nullWriter());
        check(same.links().pairs == 0 && same.records().pairs == 0);
        var changed = new StringWriter();
        var d = CompareCrafting.compare(a, b, Writer.nullWriter(), changed);
        check(d.records().pairs == 0 && d.links().pairs == 4 && d.links().removed == 1 && d.links().added == 4);
        check(d.groups().size() == 4 && d.groups().get("OUTPUT,1,c,x").added == 2);
        check(changed.toString().contains("INPUT\t1\ta:first\tb:s\t2\t3\n"));
        check(changed.toString().contains("INPUT\t1\tb:second\tb:s\t1\t0\n"));
        reject(Arrays.copyOf(base, base.length-1));
        reject(Arrays.copyOf(base, base.length+1));
        reject(sample(false,true,true));
        base[0] = 0;
        reject(base);
        System.out.println("OK FDJ1 ids=3 links=5->8 changed=4 removed=1 added=4 reordered=ok rejected=5");
    }
}

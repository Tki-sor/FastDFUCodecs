import com.sun.management.ThreadMXBean;
import dev.fastdfu.ModelLocations;
import dev.fastdfu.transform.ModelSetPatch;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * JDK 21 + release JAR + ModernFix NeoForge 5.27.26 + fastutil + Guava + ASM core/tree/commons.
 * java -XX:ActiveProcessorCount=1 -Xmx480m -cp ... CheckModelSet [benchmarkRounds]
 * Uses ModernFix's registry, entry and filtering code, without bootstrapping Minecraft.
 */
class CheckModelSet extends ClassLoader {
    private static final String OWNER = "org/embeddedt/modernfix/neoforge/dynresources/ModelBakeEventHelper";
    private static final String SELF = "refinedstorage";
    private static final int STATES = 1_548_583, ITEMS = 64_467;
    private static final ThreadMXBean MEMORY = (ThreadMXBean)ManagementFactory.getThreadMXBean();

    public record Id(String getNamespace, int index) {}
    public record Model(Id id, String variant) {}
    public record Value(int index) {}
    public interface Log {
        default void warn(String message, Object arg) {}
        default void debug(String message, Object a, Object b) {}
    }
    public static class Stubs {
        public static final Id MISSING_MODEL_LOCATION = new Id("missing", -1);
        public static final Log LOGGER = new Log() {};
    }

    private static final Map<String,String> TYPES = Map.of(
            "net/minecraft/resources/ResourceLocation", Id.class.getName(),
            "net/minecraft/client/resources/model/ModelResourceLocation", Model.class.getName(),
            "net/minecraft/client/resources/model/BakedModel", Value.class.getName(),
            "net/minecraft/client/resources/model/ModelBakery", Stubs.class.getName(),
            "org/embeddedt/modernfix/ModernFix", Stubs.class.getName(),
            "org/apache/logging/log4j/Logger", Log.class.getName());

    private final Constructor<?> constructor;
    private final Field locations;
    private final Method wrap;
    private final boolean patched;

    private static ClassNode read(String suffix, int flags) throws Exception {
        var node = new ClassNode();
        new ClassReader(OWNER + suffix).accept(node, flags);
        return node;
    }

    private Class<?> define(ClassNode node) {
        var out = new ClassWriter(0);
        node.accept(new ClassRemapper(out, new SimpleRemapper(TYPES)));
        byte[] bytes = out.toByteArray();
        return defineClass(null, bytes, 0, bytes.length);
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private static void expect(Class<? extends Throwable> error, Runnable work) {
        try { work.run(); }
        catch (Throwable failure) {
            if (failure.getClass() == error) return;
            throw failure;
        }
        throw new AssertionError("Expected " + error);
    }

    private static void guards() throws Exception {
        check(ModelSetPatch.available());
        for (int flags : new int[] {0, ClassReader.EXPAND_FRAMES, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG}) {
            var node = read("", flags);
            node.methods.getFirst().instructions.insert(new InsnNode(NOP));
            expect(IllegalStateException.class, () -> ModelSetPatch.apply(node));
            var field = read("", flags);
            field.fields.stream().filter(f -> f.name.equals("topLevelModelLocations")).findFirst().orElseThrow().access = ACC_PUBLIC;
            expect(IllegalStateException.class, () -> ModelSetPatch.apply(field));
            var good = read("", flags);
            ModelSetPatch.apply(good);
            expect(IllegalStateException.class, () -> ModelSetPatch.apply(good));
        }
    }

    CheckModelSet(boolean patched) throws Exception {
        this.patched = patched;
        var node = read("", ClassReader.EXPAND_FRAMES);
        if (patched) ModelSetPatch.apply(node);
        // Only stand in for Minecraft initialization and dependency discovery. Keep the
        // real set allocation, registry wrapping, visibility rules and all nested classes.
        var init = node.methods.stream().filter(m -> m.name.equals("<init>")).findFirst().orElseThrow();
        var allocation = Arrays.stream(init.instructions.toArray()).filter(i -> i.getOpcode() == NEW)
                .findFirst().orElseThrow();
        var code = Arrays.stream(init.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        int start = code.indexOf(allocation);
        node.methods.removeIf(m -> !Set.of("<clinit>", "createWarningRegistry", "wrapRegistry", "lambda$wrapRegistry$4").contains(m.name));
        var stub = node.visitMethod(ACC_PUBLIC, "<init>", "(Ljava/util/Map;I)V", null, null);
        stub.visitCode();
        stub.visitVarInsn(ALOAD, 0);
        stub.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        stub.visitVarInsn(ALOAD, 0);
        stub.visitVarInsn(ALOAD, 1);
        stub.visitFieldInsn(PUTFIELD, OWNER, "modelRegistry", "Ljava/util/Map;");
        stub.visitVarInsn(ALOAD, 0);
        for (int i : new int[] {0, 1, 2, 6, 7}) code.get(start + i).accept(stub);
        stub.visitInsn(RETURN);
        stub.visitMaxs(4, 3);
        stub.visitEnd();
        var visible = node.visitMethod(ACC_PRIVATE, "computeVisibleModIds", "(Ljava/lang/String;)Ljava/util/Set;", null, null);
        visible.visitCode();
        visible.visitVarInsn(ALOAD, 1);
        visible.visitMethodInsn(INVOKESTATIC, "java/util/Set", "of", "(Ljava/lang/Object;)Ljava/util/Set;", true);
        visible.visitInsn(ARETURN);
        visible.visitMaxs(1, 2);
        visible.visitEnd();
        Class<?> cls = define(node);
        for (String member : node.nestMembers) define(read(member.substring(OWNER.length()), 0));
        constructor = cls.getConstructor(Map.class, int.class);
        locations = cls.getDeclaredField("topLevelModelLocations");
        locations.setAccessible(true);
        wrap = cls.getMethod("wrapRegistry", String.class);
    }

    @SuppressWarnings("unchecked")
    private Set<Model> keys(Object owner) throws Exception {
        var keys = (Set<Model>)locations.get(owner);
        check(keys.getClass() == (patched ? ModelLocations.class : ObjectLinkedOpenHashSet.class));
        return keys;
    }

    @SuppressWarnings("unchecked")
    private Map<Model,Value> view(Object owner, boolean filtered) throws Exception {
        return (Map<Model,Value>)wrap.invoke(owner, filtered ? SELF : "example");
    }

    private record Direction(int rank) {
        @Override public int hashCode() { return 1; }
        @Override public boolean equals(Object o) { return o instanceof Direction d && rank <= d.rank; }
    }

    private static final class Stop extends RuntimeException {}

    private static void readOnly(Set<Model> keys) {
        var it = keys.iterator();
        expect(UnsupportedOperationException.class, it::remove);
        expect(UnsupportedOperationException.class, keys::clear);
        expect(UnsupportedOperationException.class, () -> keys.remove(null));
        expect(UnsupportedOperationException.class, () -> keys.add(null));
        if (!keys.isEmpty()) {
            expect(Stop.class, () -> it.forEachRemaining(k -> { throw new Stop(); }));
            expect(UnsupportedOperationException.class, it::remove);
            check(it.next() == keys.toArray()[1]);
        }
        it.forEachRemaining(k -> {});
        expect(NoSuchElementException.class, it::next);
    }

    private static void capacity(Set<Model> original, Set<Model> next) throws Exception {
        var membership = next.getClass().getDeclaredField("keys");
        membership.setAccessible(true);
        Object index = membership.get(next);
        var linkedN = original.getClass().getDeclaredField("n");
        var denseN = index.getClass().getDeclaredField("n");
        linkedN.setAccessible(true);
        denseN.setAccessible(true);
        check(linkedN.getInt(original) == denseN.getInt(index));
    }

    private static void compare(CheckModelSet a, CheckModelSet b) throws Exception {
        Set<Direction> x = new ObjectLinkedOpenHashSet<>(16), y = new ModelLocations<>(16);
        for (int rank : new int[] {5, 7, 1, 2, 0, 5}) {
            Direction d = new Direction(rank);
            check(x.contains(d) == y.contains(d));
            check(x.add(d) == y.add(d));
        }
        check(x.add(null) == y.add(null) && x.add(null) == y.add(null) && y.contains(null));
        check(x.toString().equals(y.toString()) && x.hashCode() == y.hashCode());
        for (var s : List.of(x, y)) {
            var done = Collections.unmodifiableSet(s).iterator();
            done.forEachRemaining(k -> {});
            done.forEachRemaining(null);
            expect(NoSuchElementException.class, done::next);
        }
        for (int n : new int[] {0, 1, 64, 8192}) {
            Object left = a.constructor.newInstance(new HashMap<>(), n);
            Object right = b.constructor.newInstance(new HashMap<>(), n);
            Set<Model> orig = a.keys(left), next = b.keys(right);
            capacity(orig, next);
            if (n != 0) {
                var keys = sample(2048);
                for (Model model : keys) {
                    check(orig.add(model) == next.add(model));
                    check(orig.add(new Model(model.id, model.variant)) == next.add(new Model(model.id, model.variant)));
                }
                var extra = new Id(SELF, 10001);
                var others = Arrays.asList(new Model(extra, "Aa"), new Model(extra, "BB"), keys[0]);
                check(orig.addAll(others) == next.addAll(others));
                check(orig.addAll(others) == next.addAll(others));
                check(next.size() == keys.length + 2);
            }
            for (boolean filtered : new boolean[] {false, true}) {
                var l = a.view(left, filtered);
                var r = b.view(right, filtered);
                Set<Model> ref = l.keySet(), got = r.keySet();
                check(ref.size() == got.size() && ref.equals(got) && got.equals(ref));
                check(ref.hashCode() == got.hashCode() && ref.toString().equals(got.toString()));
                check(ref.spliterator().characteristics() == got.spliterator().characteristics());
                check(ref.stream().toList().equals(got.stream().toList()));
                check(ref.parallelStream().toList().equals(got.parallelStream().toList()));
                var order = new ArrayList<Model>();
                got.forEach(order::add);
                check(new ArrayList<>(ref).equals(order));
                readOnly(ref);
                readOnly(got);
                for (Model key : orig) {
                    check(l.containsKey(key) == r.containsKey(key));
                    check(ref.contains(key) == got.contains(key));
                }
                check(l.containsKey("foreign") == r.containsKey("foreign"));
                var i = l.entrySet().iterator();
                var j = r.entrySet().iterator();
                expect(UnsupportedOperationException.class, () -> r.entrySet().removeAll(Set.of()));
                while (i.hasNext()) {
                    var p = i.next();
                    var q = j.next();
                    check(p.getKey() == q.getKey());
                    check(Objects.equals(p.setValue(new Value(2)), q.setValue(new Value(2))));
                    check(Objects.equals(p.getValue(), q.getValue()));
                }
                check(!j.hasNext());
                expect(NoSuchElementException.class, j::next);
                expect(UnsupportedOperationException.class, j::remove);
                var leftCalls = new ArrayList<Model>();
                var rightCalls = new ArrayList<Model>();
                l.replaceAll((key, value) -> { leftCalls.add(key); return value; });
                r.replaceAll((key, value) -> { rightCalls.add(key); return value; });
                check(leftCalls.equals(rightCalls) && leftCalls.equals(order));
            }
        }
    }

    private static Model[] sample(int n) {
        Model[] keys = new Model[n];
        String[] variants = new String[16];
        for (int i = 0; i < 16; i++) variants[i] = "age=" + i;
        Id id = null;
        for (int i = 0; i < n; i++) {
            boolean item = i >= STATES;
            if (item || i % 16 == 0) id = new Id((i / 16) % 8 == 0 ? SELF : "other", i);
            keys[i] = new Model(id, item ? "inventory" : variants[i % 16]);
        }
        return keys;
    }

    private static int scan(Set<Model> keys) {
        int hash = 1;
        for (Model key : keys) hash = hash * 31 + key.id.index;
        return hash;
    }

    private record Result(int size, int full, int filtered, int hits) {}

    private Result measure(int round, Model[] input) throws Exception {
        if (round > 0) System.gc();
        long before = MEMORY.getCurrentThreadAllocatedBytes(), start = System.nanoTime();
        Object owner = constructor.newInstance(Map.of(), input.length);
        Set<Model> keys = keys(owner);
        for (Model key : input) keys.add(key);
        long built = System.nanoTime(), allocation = MEMORY.getCurrentThreadAllocatedBytes() - before;
        var all = view(owner, false).keySet();
        var visible = view(owner, true).keySet();
        long begin = System.nanoTime();
        int full = scan(all);
        long middle = System.nanoTime();
        int filtered = scan(visible);
        long end = System.nanoTime();
        int hits = 0;
        for (int i = 0; i < input.length; i += 8) if (all.contains(input[i])) hits++;
        long queried = System.nanoTime();
        check(keys.size() == input.length && hits == (input.length + 7) / 8);
        if (round > 0) System.out.printf(Locale.ROOT, "%d,%s,%d,%.3f,%.3f,%.3f,%.3f%n", round,
                patched ? "dense" : "linked", allocation, (built - start) / 1e6, (middle - begin) / 1e6,
                (end - middle) / 1e6, (queried - end) / 1e6);
        return new Result(keys.size(), full, filtered, hits);
    }

    public static void main(String[] args) throws Exception {
        guards();
        var a = new CheckModelSet(false);
        var b = new CheckModelSet(true);
        compare(a, b);
        System.out.println("PASS ModernFix model set guards, equality, unmodifiable views and iteration");
        int rounds = args.length == 0 ? 0 : Integer.parseInt(args[0]);
        if (rounds <= 0) return;
        var warm = sample(51_200);
        for (int i = 0; i < 9; i++) check(a.measure(0, warm).equals(b.measure(0, warm)));
        var input = sample(STATES + ITEMS);
        System.out.println("round,set,allocatedBytes,buildMs,fullScanMs,filteredScanMs,containsMs");
        for (int i = 1; i <= rounds; i++) {
            var first = (i % 2 == 0 ? a : b).measure(i, input);
            var second = (i % 2 == 0 ? b : a).measure(i, input);
            check(first.equals(second));
        }
    }
}

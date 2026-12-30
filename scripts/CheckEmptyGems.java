package dev.fastdfu.transform;

import com.google.common.collect.ImmutableList;
import com.sun.management.ThreadMXBean;
import java.lang.invoke.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.stream.Stream;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Run offline against ASM, ASM Commons, Guava, FastDFU and the optional Apotheosis resource. */
@SuppressWarnings("deprecation")
public final class CheckEmptyGems {
    private static final String OWNER = "dev/shadowsoffire/apotheosis/socket/SocketedGems";
    private static final String ADD = "addModifiers", ENCH = "getEnchantmentLevels", STREAM = "streamValidGems";
    private static final List<String> trace = new ArrayList<>();
    private static final Event event = new Event();
    private static final RuntimeException stop = new IllegalArgumentException("sentinel");
    public static final class Event {}
    public record Gem(int id) {
        public boolean isValid() { trace.add("test" + id); if (id == -2) throw stop; return id != 0; }
        public void addModifiers(Event e) { visit("add", e); }
        public void getEnchantmentLevels(Event e) { visit("ench", e); }
        private void visit(String what, Event e) {
            check(e == event, "event identity");
            trace.add(what + id);
            if (id == -1) throw stop;
        }
    }
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static ClassNode read(int flags) throws Exception {
        var node = new ClassNode();
        try (var in = CheckEmptyGems.class.getClassLoader().getResourceAsStream(OWNER + ".class")) {
            new ClassReader(Objects.requireNonNull(in)).accept(node, flags);
        }
        return node;
    }
    private static byte[] bytes(ClassNode n, int flags) {
        var writer = new ClassWriter(flags);
        n.accept(writer);
        return writer.toByteArray();
    }
    private static void reject(ClassNode n, String name) {
        byte[] before = bytes(n, 0);
        try { EmptyGemsPatch.apply(n); throw new AssertionError("accepted " + name); }
        catch (IllegalStateException expected) { check(Arrays.equals(before, bytes(n, 0)), "partial edit " + name); }
    }
    private static void negatives() throws Exception {
        for (String method : List.of("<clinit>", "<init>", ADD, ENCH, STREAM, "lambda$addModifiers$0", "lambda$getEnchantmentLevels$8")) {
            var n = read(0);
            n.methods.stream().filter(m -> method.equals(m.name)).findFirst().orElseThrow().instructions.insert(new InsnNode(NOP));
            reject(n, method);
        }
        for (String name : List.of("EMPTY", "gems")) {
            var n = read(0);
            n.fields.stream().filter(f -> name.equals(f.name)).findFirst().orElseThrow().access &= ~ACC_FINAL;
            reject(n, name);
        }
        var n = read(0);
        EmptyGemsPatch.apply(n);
        reject(n, "duplicate");
    }
    private static final class Fixture extends ClassLoader {
        final Object empty;
        final MethodHandle make, add, ench, stream;
        Fixture(boolean changed, int reader, int writer) throws Throwable {
            super(CheckEmptyGems.class.getClassLoader());
            var n = read(reader);
            if (changed) EmptyGemsPatch.apply(n);
            // Keep the original stream, constructor, singleton initialization and terminal bytecode.
            // Only the external gem and event types are test doubles.
            n.methods.removeIf(m -> !Set.of("<clinit>", "<init>", ADD, ENCH, STREAM,
                    "lambda$addModifiers$0", "lambda$getEnchantmentLevels$8", "equals", "hashCode", "toString", "gems").contains(m.name));
            n.interfaces.clear();
            n.signature = null;
            var slim = new ClassNode();
            n.accept(new ClassRemapper(slim, new SimpleRemapper(Map.of(
                    "dev/shadowsoffire/apotheosis/socket/gem/GemInstance", Type.getInternalName(Gem.class),
                    "dev/shadowsoffire/apothic_attributes/modifiers/StackAttributeModifiersEvent", Type.getInternalName(Event.class),
                    "net/neoforged/neoforge/event/enchanting/GetEnchantmentLevelEvent", Type.getInternalName(Event.class)))));
            var b = bytes(slim, writer);
            var c = defineClass(null, b, 0, b.length);
            empty = c.getField("EMPTY").get(null);
            var lookup = MethodHandles.lookup();
            make = lookup.unreflectConstructor(c.getConstructor(ImmutableList.class));
            var type = MethodType.methodType(void.class, Object.class, Event.class);
            add = lookup.unreflect(c.getMethod(ADD, Event.class)).asType(type);
            ench = lookup.unreflect(c.getMethod(ENCH, Event.class)).asType(type);
            stream = lookup.unreflect(c.getMethod(STREAM));
        }
        void test() throws Throwable {
            Object another = make.invoke(ImmutableList.of());
            check(another != empty, "noncanonical empty");
            Stream<?> first = (Stream<?>)stream.invoke(empty);
            Stream<?> second = (Stream<?>)stream.invoke(empty);
            check(first != second && first.count() == 0 && second.count() == 0, "fresh public streams");
            for (var call : List.of(add, ench)) {
                var prefix = call == add ? "add" : "ench";
                trace.clear();
                call.invokeExact(empty, event);
                call.invokeExact(another, event);
                check(trace.isEmpty(), "no callbacks");
                Object normal = make.invoke(ImmutableList.of(new Gem(1), new Gem(0), new Gem(2)));
                call.invokeExact(normal, event);
                check(trace.equals(List.of("test1",prefix+"1","test0","test2",prefix+"2")), "ordered " + trace);
                for (int id : new int[]{-1,-2}) {
                    trace.clear();
                    Object failing = make.invoke(ImmutableList.of(new Gem(id), new Gem(3)));
                    try { call.invokeExact(failing, event); throw new AssertionError("exception suppressed"); }
                    catch (IllegalArgumentException ex) { check(ex == stop, "exception identity"); }
                    check(trace.equals(id == -1 ? List.of("test-1", prefix+"-1") : List.of("test-2")), "early exit");
                }
            }
        }
        long allocations(boolean canonical) throws Throwable {
            var bean = (ThreadMXBean)ManagementFactory.getThreadMXBean();
            Object value = canonical ? empty : make.invoke(ImmutableList.of());
            long[] samples = new long[5];
            for (int i = -1; i < 5; i++) {
                long start = bean.getCurrentThreadAllocatedBytes();
                for (int r = 0; r < 10000; r++) {
                    add.invokeExact(value, event);
                    ench.invokeExact(value, event);
                }
                if (i >= 0) samples[i] = bean.getCurrentThreadAllocatedBytes() - start;
            }
            Arrays.sort(samples);
            return Math.round(samples[2] / 10000.0);
        }
    }
    public static void main(String[] args) throws Throwable {
        if (List.of(args).contains("absent")) {
            check(!EmptyGemsPatch.available(), "missing or changed Apotheosis");
            System.out.println("ok unavailable");
            return;
        }
        check(EmptyGemsPatch.available(), "resource pin");
        negatives();
        for (int mode = 0; mode < 3; mode++) {
            int reader = mode == 0 ? 0 : ClassReader.EXPAND_FRAMES;
            int writer = mode == 2 ? ClassWriter.COMPUTE_FRAMES : 0;
            var a = new Fixture(false, reader, writer);
            var b = new Fixture(true, reader, writer);
            long hits = dev.fastdfu.Stats.EMPTY_GEMS.count();
            a.test();
            b.test();
            if (dev.fastdfu.Options.DIAGNOSTICS)
                check(dev.fastdfu.Stats.EMPTY_GEMS.count() - hits == 2, "only the singleton can skip both terminal calls");
            if (mode == 1 && List.of(args).contains("measure")) for (boolean canonical : new boolean[]{true,false}) {
                long before = a.allocations(canonical), after = b.allocations(canonical);
                System.out.printf("canonical=%s bytes/two-calls original=%d candidate=%d%n", canonical, before, after);
                check(canonical ? before > after : before == after, "unexpected allocation delta");
            }
        }
        System.out.println("ok 3 before/after pairs, 10 negative cases");
    }
}

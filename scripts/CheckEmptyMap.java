package dev.fastdfu.transform;

import com.sun.management.ThreadMXBean;
import it.unimi.dsi.fastutil.objects.*;
import java.io.*;
import java.lang.invoke.*;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Real class/method fixtures, with game bootstrap and unrelated methods stripped. */
@SuppressWarnings({"unchecked", "deprecation"})
public final class CheckEmptyMap {
    private static final String DIR = "net/minecraft/core/component/";
    private static final String OWNER = DIR + "PatchedDataComponentMap";
    private static final String DATA = DIR + "DataComponentPatch";
    private static final String BASE = DIR + "DataComponentMap";
    private static final String OWN = "ensureMapOwnership";
    private static final String LI = "net/caffeinemc/mods/lithium/mixin/util/item_component_and_count_tracking/PatchedDataComponentMapMixin";
    private static final String FC = "malte0811/ferritecore/mixin/datacomponents/PatchedDataComponentMapMixin";
    private static final String CI = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    private static final String ARRAY = "it/unimi/dsi/fastutil/objects/Reference2ObjectArrayMap";
    private static final String REF = "Lit/unimi/dsi/fastutil/objects/Reference2ObjectMap;";
    private static final String HANDLER = "handler$test$lithium$trackBeforeChange";
    private static final String ATM_HANDLER = "handler$ckp000$lithium$trackBeforeChange";
    private static final int ATM_LAYOUT = 3;
    private static final Reference2ObjectMap<Object,Object> EMPTY = Reference2ObjectMaps.emptyMap();
    private static int assertions;
    private static int rejected;
    private static volatile Object sink;

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    @FunctionalInterface interface Run { void execute() throws Throwable; }
    private static Throwable fails(Class<? extends Throwable> type, Run r) {
        try { r.execute(); }
        catch (Throwable t) {
            if (type.isInstance(t)) { assertions++; return t; }
            throw new AssertionError("Expected " + type, t);
        }
        throw new AssertionError("Expected failure " + type);
    }

    private static ClassNode read(String name, int flags) throws IOException {
        try (var in = CheckEmptyMap.class.getClassLoader().getResourceAsStream(name + ".class")) {
            var node = new ClassNode();
            new ClassReader(Objects.requireNonNull(in, name)).accept(node, flags);
            return node;
        }
    }

    private static MethodNode method(ClassNode n, String name) {
        return n.methods.stream().filter(m -> name.equals(m.name)).findFirst().orElseThrow();
    }
    private static FieldNode declared(ClassNode n, String name) {
        return n.fields.stream().filter(f -> name.equals(f.name)).findFirst().orElseThrow();
    }
    private static AbstractInsnNode op(ClassNode n, int index) {
        return Arrays.stream(method(n, OWN).instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList().get(index);
    }
    private static byte[] bytes(ClassNode n, int flags) {
        var out = new ClassWriter(flags);
        n.accept(out);
        return out.toByteArray();
    }
    private static byte[] rest(ClassNode n) {
        var container = new ClassNode();
        for (var m : n.methods) if (!OWN.equals(m.name)) container.methods.add(m);
        return RadioPatch.methods(container);
    }
    private static void reject(ClassNode n, String why) {
        byte[] before = bytes(n, 0);
        fails(IllegalStateException.class, () -> EmptyMapPatch.apply(n));
        check(Arrays.equals(before, bytes(n, 0)), "partial rewrite " + why);
        rejected++;
    }
    private static void bad(String why, Consumer<ClassNode> change) throws Exception {
        var n = read(OWNER, 0);
        change.accept(n);
        reject(n, why);
    }
    private static void negative() throws Exception {
        bad("wrong owner", n -> n.name += "Other");
        bad("version", n -> n.version = V17);
        bad("declared patch", n -> declared(n, "patch").access |= ACC_FINAL);
        bad("declared cow", n -> n.fields.removeIf(f -> f.name.equals("copyOnWrite")));
        for (int access : new int[]{0, ACC_PROTECTED, ACC_PUBLIC}) {
            bad("patch access " + access, n -> declared(n, "patch").access = access);
        }
        for (int access : new int[]{0, ACC_PROTECTED, ACC_PUBLIC | ACC_PRIVATE}) {
            bad("cow access " + access, n -> declared(n, "copyOnWrite").access = access);
        }
        for (int visibility : new int[]{ACC_PRIVATE, ACC_PUBLIC}) {
            for (int extra : new int[]{ACC_STATIC, ACC_FINAL, ACC_VOLATILE, ACC_TRANSIENT, ACC_SYNTHETIC}) {
                bad("cow flags " + (visibility | extra), n -> declared(n, "copyOnWrite").access = visibility | extra);
            }
        }
        bad("public cow wrong type", n -> {
            declared(n, "copyOnWrite").access = ACC_PUBLIC;
            declared(n, "copyOnWrite").desc = "I";
        });
        var changedLayout = read(OWNER, ClassReader.EXPAND_FRAMES);
        mixins(changedLayout, ATM_LAYOUT, ClassReader.EXPAND_FRAMES);
        declared(changedLayout, "patch").access = ACC_PUBLIC;
        reject(changedLayout, "public patch in ATM10");
        bad("descriptor", n -> method(n, OWN).desc = "(I)V");
        bad("method access", n -> method(n, OWN).access |= ACC_STATIC);
        bad("duplicate", n -> n.methods.add(method(n, OWN)));
        bad("changed name", n -> method(n, OWN).name += "New");
        bad("other variable", n -> ((VarInsnNode)op(n, 6)).var = 1);
        bad("changed branch", n -> ((JumpInsnNode)op(n, 2)).setOpcode(IFNE));
        bad("other branch target", n -> {
            var label = new LabelNode();
            method(n, OWN).instructions.insertBefore(op(n, 10), label);
            ((JumpInsnNode)op(n, 2)).label = label;
        });
        bad("other field", n -> ((FieldInsnNode)op(n, 7)).name = "other");
        bad("other putfield", n -> ((FieldInsnNode)op(n, 9)).owner = "other");
        bad("different map", n -> ((TypeInsnNode)op(n, 4)).desc += "Other");
        bad("wrong constructor owner", n -> ((MethodInsnNode)op(n, 8)).owner = "java/lang/Object");
        bad("java.util.Map overload", n -> ((MethodInsnNode)op(n, 8)).desc = "(Ljava/util/Map;)V");
        bad("constructor call before assignment", n -> method(n, OWN).instructions.insertBefore(op(n, 9), new InsnNode(NOP)));
        bad("unexpected extension", n -> method(n, OWN).instructions.insert(new InsnNode(NOP)));
        bad("extra frame", n -> method(n, OWN).instructions.insertBefore(op(n, 5), new FrameNode(F_SAME,0,null,0,null)));
        bad("unexpected return", n -> method(n, OWN).instructions.add(new InsnNode(RETURN)));
        bad("changed ownership write", n -> method(n, OWN).instructions.set(op(n, 11), new InsnNode(ICONST_1)));
        bad("exception handler", n -> {
            LabelNode begin = new LabelNode(), end = new LabelNode();
            method(n, OWN).instructions.insert(begin);
            method(n, OWN).instructions.insertBefore(op(n, 13), end);
            method(n, OWN).tryCatchBlocks.add(new TryCatchBlockNode(begin,end,end,null));
        });
        var extra = read(OWNER, 0);
        mixins(extra, 1, 0);
        ((MethodInsnNode)op(extra, 6)).name = "handler$other$callback";
        reject(extra, "unknown callback");
        var cancel = read(OWNER, 0);
        mixins(cancel, 1, 0);
        method(cancel, OWN).instructions.set(op(cancel, 4), new InsnNode(ICONST_1));
        reject(cancel, "cancellable callback");
        var twice = read(OWNER, 0);
        EmptyMapPatch.apply(twice);
        reject(twice, "second application");
    }

    // Import actual installed mod method bodies into the isolation fixture. Only the injection site
    // and the generated Mixin handler name are synthesized, no mod or game bootstrap runs.
    private static void callback(ClassNode node, ClassNode source, String old, String name,
                                 String where, boolean head, boolean argNull) {
        var original = method(source, old);
        var handler = new MethodNode(ACC_PRIVATE, name, original.desc, null, null);
        original.accept(new MethodRemapper(handler, new SimpleRemapper(source.name, node.name)));
        node.methods.add(handler);
        var target = method(node, where);
        var insns = new InsnList();
        insns.add(new VarInsnNode(ALOAD, 0));
        if (argNull) insns.add(new InsnNode(ACONST_NULL));
        else {
            insns.add(new TypeInsnNode(NEW, CI));
            insns.add(new InsnNode(DUP));
            insns.add(new LdcInsnNode(where));
            insns.add(new InsnNode(ICONST_0));
            insns.add(new MethodInsnNode(INVOKESPECIAL, CI, "<init>", "(Ljava/lang/String;Z)V", false));
        }
        insns.add(new MethodInsnNode(argNull ? INVOKESPECIAL : INVOKEVIRTUAL, OWNER, name, original.desc, false));
        target.maxStack = Math.max(5, target.maxStack);
        if (head) target.instructions.insert(insns);
        else {
            for (var i : target.instructions) if (i.getOpcode() == RETURN) {
                target.instructions.insertBefore(i, insns);
                return;
            }
            throw new AssertionError("Missing return");
        }
    }
    private static void mixins(ClassNode n, int mode, int flags) throws IOException {
        if (mode == 0) return;
        var lithium = read(LI, flags);
        var ferrite = read(FC, flags);
        n.fields.add(lithium.fields.stream().filter(f -> f.name.equals("subscriber")).findFirst().orElseThrow());
        boolean atm = mode == ATM_LAYOUT;
        callback(n, lithium, "trackBeforeChange", atm ? ATM_HANDLER : HANDLER, OWN, true, mode == 2 || atm);
        if (atm) {
            declared(n, "copyOnWrite").access = ACC_PUBLIC;
            method(n, OWN).maxStack = 7;
        }
        callback(n, ferrite, "saveMemoryIfEmpty", "handler$test$ferritecore$saveMemoryIfEmpty", "restorePatch", false, false);
    }

    private static ClassNode shell(ClassNode n) {
        var out = new ClassNode();
        out.visit(n.version, n.access, n.name, null, n.superName, null);
        return out;
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        var f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static final class Fixture extends ClassLoader {
        final Class<?> owner, data;
        final Field map, cow, contents, subscriber;
        final Object emptyData;
        final MethodHandle create, ensure, restore, copy, asPatch, patch;
        final boolean optimized;
        private Class<?> install(ClassNode n, int flags) {
            var b = bytes(n, flags);
            return defineClass(n.name.replace('/', '.'), b, 0, b.length);
        }
        Fixture(boolean optimized, int mode, int flags, int writer) throws Throwable {
            super(CheckEmptyMap.class.getClassLoader());
            this.optimized = optimized;
            boolean onlyOwnershipFramesMissing = flags == ClassReader.SKIP_FRAMES && writer == 0;
            if (onlyOwnershipFramesMissing) flags = 0;
            var raw = read(OWNER, flags);
            mixins(raw, mode, flags);
            if (onlyOwnershipFramesMissing) {
                var code = method(raw, OWN).instructions;
                for (var i : code.toArray()) if (i instanceof FrameNode) code.remove(i);
            }
            byte[] unchanged = rest(raw);
            var ctor = Arrays.stream(method(raw, OWN).instructions.toArray())
                    .filter(i -> i instanceof MethodInsnNode c && c.owner.equals(ARRAY))
                    .map(i -> (MethodInsnNode)i).findFirst().orElseThrow();
            check(ctor.desc.equals("(" + REF + ")V"), "specialized descriptor");
            if (optimized) EmptyMapPatch.apply(raw);
            if (mode == ATM_LAYOUT) {
                check(declared(raw, "copyOnWrite").access == ACC_PUBLIC && declared(raw, "patch").access == ACC_PRIVATE,
                        "ATM10 field access preserved");
                check(op(raw, 0) instanceof VarInsnNode self && self.getOpcode() == ALOAD && self.var == 0
                        && op(raw, 1).getOpcode() == ACONST_NULL
                        && op(raw, 2) instanceof MethodInsnNode h && h.getOpcode() == INVOKESPECIAL
                        && !h.itf && OWNER.equals(h.owner) && ATM_HANDLER.equals(h.name) && ("(L" + CI + ";)V").equals(h.desc)
                        && op(raw, 3).getOpcode() == ALOAD && op(raw, 4) instanceof FieldInsnNode read
                        && read.getOpcode() == GETFIELD && "copyOnWrite".equals(read.name), "ATM10 Lithium HEAD preserved");
            }
            check(Arrays.equals(unchanged, rest(raw)), "methods outside ownership changed");
            // Verify the full class can be written and parsed twice before stripping unrelated code.
            var reread = new ClassNode();
            new ClassReader(bytes(raw, 0)).accept(reread, flags);
            bytes(reread, 0);
            var base = install(shell(read(BASE, flags)), writer);
            var pd = read(DATA, flags);
            var slim = shell(pd);
            for (var f : pd.fields) if (f.name.equals("map") || f.name.equals("EMPTY")) {
                if (f.name.equals("EMPTY")) f.access &= ~ACC_FINAL;
                slim.fields.add(f);
            }
            slim.methods.add(method(pd, "<init>"));
            data = install(slim, writer);
            var lookup = MethodHandles.lookup();
            var p = data.getDeclaredConstructor(Reference2ObjectMap.class);
            p.setAccessible(true);
            patch = lookup.unreflectConstructor(p).asType(MethodType.methodType(Object.class, Reference2ObjectMap.class));
            emptyData = patch.invoke(EMPTY);
            field(data, "EMPTY").set(null, emptyData);
            contents = field(data, "map");

            var stripped = shell(reread);
            for (var f : reread.fields) if (Set.of("patch","copyOnWrite","prototype","subscriber").contains(f.name)) stripped.fields.add(f);
            for (var m : reread.methods) if (Set.of("<init>",OWN,"restorePatch","copy","asPatch").contains(m.name)
                    || m.name.startsWith("handler$")) stripped.methods.add(m);
            owner = install(stripped, writer);
            map = field(owner, "patch");
            cow = field(owner, "copyOnWrite");
            subscriber = mode == 0 ? null : field(owner, "subscriber");
            create = lookup.unreflectConstructor(owner.getConstructor(base)).asType(MethodType.methodType(Object.class, Object.class));
            var e = owner.getDeclaredMethod(OWN);
            e.setAccessible(true);
            ensure = lookup.unreflect(e).asType(MethodType.methodType(void.class, Object.class));
            restore = lookup.unreflect(owner.getDeclaredMethod("restorePatch", data)).asType(MethodType.methodType(void.class, Object.class, Object.class));
            copy = lookup.unreflect(owner.getDeclaredMethod("copy")).asType(MethodType.methodType(Object.class, Object.class));
            asPatch = lookup.unreflect(owner.getDeclaredMethod("asPatch")).asType(MethodType.methodType(Object.class, Object.class));
        }
        Object fresh() throws Throwable { return (Object) create.invokeExact((Object)null); }
        Reference2ObjectMap<Object,Object> get(Object target) throws Throwable {
            return (Reference2ObjectMap<Object,Object>)map.get(target);
        }
        void state(Object target, Reference2ObjectMap<?,?> value, boolean flag) throws Exception {
            map.set(target, value);
            cow.setBoolean(target, flag);
        }
        void checkState(Object target, Object value, boolean flag, String where) throws Throwable {
            check(get(target) == value && cow.getBoolean(target) == flag, where);
        }
        void watch(Object target, Run action) throws Exception {
            var t = subscriber.getType();
            var impl = Proxy.newProxyInstance(t.getClassLoader(), new Class<?>[]{t}, (s,m,a) -> {
                check(m.getName().equals("lithium$notify") && a[0] == target && a[1].equals(0), "subscriber");
                action.execute();
                return null;
            });
            subscriber.set(target, impl);
        }
        Reference2ObjectArrayMap<Object,Object> own(Reference2ObjectMap<Object,Object> value) throws Throwable {
            Object s = fresh();
            state(s, value, true);
            ensure.invokeExact(s);
            var owned = get(s);
            check(!cow.getBoolean(s) && owned != value && owned.getClass() == Reference2ObjectArrayMap.class, "owned");
            ensure.invokeExact(s);
            checkState(s, owned, false, "second ownership");
            return (Reference2ObjectArrayMap<Object,Object>) owned;
        }
    }

    private static Object[] backing(Object m, String fieldName) throws Exception {
        return (Object[])field(Reference2ObjectArrayMap.class, fieldName).get(m);
    }
    private static void capacity(Object m, int n) throws Exception {
        check(backing(m,"key").length == n && backing(m,"value").length == n, "capacity " + n);
    }
    private static void singleton() {
        check(EMPTY == Reference2ObjectMaps.EMPTY_MAP && EMPTY == Reference2ObjectMaps.emptyMap(), "identity");
        check(((Reference2ObjectMaps.EmptyMap<?,?>)EMPTY).clone() == EMPTY, "immutable singleton clone");
        fails(UnsupportedOperationException.class, () -> EMPTY.defaultReturnValue("sentinel"));
        fails(UnsupportedOperationException.class, () -> EMPTY.put("k", "v"));
        fails(UnsupportedOperationException.class, () -> EMPTY.putAll(Map.of("k","v")));
        EMPTY.clear();
        check(EMPTY.defaultReturnValue() == null && EMPTY.get("k") == null && EMPTY.isEmpty(), "singleton unchanged");
        check(EMPTY.keySet().isEmpty() && EMPTY.values().isEmpty() && EMPTY.reference2ObjectEntrySet().isEmpty(), "empty views");
    }
    private static void mutable(Fixture f) throws Throwable {
        var a = f.own(EMPTY);
        var b = f.own(EMPTY);
        check(a != b && a.defaultReturnValue() == null && b.defaultReturnValue() == null, "fresh maps");
        for (var m : List.of(a,b)) {
            capacity(m,0);
            check((backing(m, "key") == ObjectArrays.EMPTY_ARRAY) == f.optimized, "zero key");
            check((backing(m, "value") == ObjectArrays.EMPTY_ARRAY) == f.optimized, "zero values");
            check((backing(m, "value") == backing(m, "key")) == f.optimized, "zero sharing");
        }
        var keys = a.keySet();
        var entries = a.reference2ObjectEntrySet();
        var values = a.values();
        check(keys.isEmpty() && entries.isEmpty() && values.isEmpty(), "fresh views");
        check(keys == a.keySet() && entries == a.reference2ObjectEntrySet() && values == a.values(), "view ownership");
        check(keys != b.keySet() && entries != b.reference2ObjectEntrySet() && values != b.values(), "independent views");
        Object sentinel = new Object();
        a.defaultReturnValue(sentinel);
        check(a.get("missing") == sentinel && b.get("missing") == null && EMPTY.get("missing") == null, "default isolation");
        var clone = a.clone();
        check(clone != a && clone.defaultReturnValue() == sentinel && clone.keySet() != keys
                && clone.values() != values && clone.reference2ObjectEntrySet() != entries, "clone empty views");
        capacity(clone,0);
        check(backing(clone, "key") != backing(a, "key") && backing(clone, "value") != backing(a, "value"), "clone storage");
        clone.defaultReturnValue("other");
        clone.put(null, "clone");
        capacity(clone,2);
        check(a.isEmpty() && a.get(null) == sentinel, "clone first put isolation");

        Object k = new String("k"), equal = new String("k");
        check(a.put(k, "one") == sentinel && a.get(equal) == sentinel, "identity key and default");
        capacity(a, 2);
        check(backing(a,"key") != backing(a,"value") && backing(a,"key") != backing(b,"key"), "private first growth");
        check(keys.contains(k) && values.contains("one") && entries.iterator().next().getKey() == k, "live views");
        check(a.put(equal, null) == sentinel && a.containsKey(equal) && a.get(equal) == null, "null value");
        capacity(a, 2);
        a.put(null, "three");
        capacity(a, 4);
        var populated = a.clone();
        check(populated.size() == 3 && populated.get(k).equals("one") && populated.get(null).equals("three"), "clone data");
        check(populated.keySet() != keys && populated.reference2ObjectEntrySet() != entries && populated.values() != values, "clone views");
        check(keys.remove(equal) && a.size() == 2 && populated.containsKey(equal), "remove key");
        var it = entries.iterator();
        it.next();
        it.remove();
        check(a.size() == 1 && values.size() == 1 && populated.size() == 3, "remove by iterator");
        values.clear();
        check(a.isEmpty() && keys.isEmpty() && entries.isEmpty() && a.defaultReturnValue() == sentinel, "clear views");
        capacity(a,4);
        a.putAll(populated);
        check(a.size() == 3 && a.get(null).equals("three") && b.isEmpty(), "bulk copy");
        a.clear();
        for (int i = 0; i < 17; ++i) {
            a.put(new Object(), i);
            capacity(a, i < 4 ? 4 : i < 8 ? 8 : i < 16 ? 16 : 32);
        }
        check(b.isEmpty() && EMPTY.isEmpty() && EMPTY.defaultReturnValue() == null, "singleton fully isolated");
    }

    private static final class Custom extends Reference2ObjectArrayMap<Object,Object> {
        final StringBuilder log = new StringBuilder();
        final RuntimeException failure = new IllegalArgumentException("sentinel");
        int failAt;
        @Override public int size() {
            log.append('s');
            if (failAt == 1) throw failure;
            return super.size();
        }
        @Override public FastEntrySet<Object,Object> reference2ObjectEntrySet() {
            log.append('e');
            if (failAt == 2) throw failure;
            return super.reference2ObjectEntrySet();
        }
        @Override public boolean isEmpty() { throw new AssertionError("isEmpty called"); }
        @Override public boolean equals(Object other) { throw new AssertionError("equals called"); }
        @Override public int hashCode() { throw new AssertionError("hashCode called"); }
    }
    private static void fallback(Fixture f) throws Throwable {
        Object k = new Object(), v = new Object();
        for (boolean filled : new boolean[]{false,true}) {
            Custom c = new Custom();
            c.defaultReturnValue("foreign");
            if (filled) c.put(k,v);
            c.log.setLength(0);
            var expected = new Reference2ObjectArrayMap<>(c);
            String events = c.log.toString();
            c.log.setLength(0);
            var result = f.own(c);
            check(events.equals(c.log.toString()) && events.contains("e") && events.contains("s"), "custom map events");
            check(result.defaultReturnValue() == null && result.get(new Object()) == null && c.get(new Object()).equals("foreign"), "custom default");
            check(result.get(k) == expected.get(k) && result.size() == expected.size(), "custom contents");
            capacity(result,filled ? 1 : 0);
            check(backing(result,"key") != ObjectArrays.EMPTY_ARRAY, "noncanonical empty copy");
            result.put(k, new Object());
            check(c.get(k) == (filled ? v : "foreign"), "source intact");
        }
        for (int i : new int[]{1,2}) {
            var c = new Custom();
            c.failAt = i;
            var s = f.fresh();
            f.state(s,c,true);
            check(fails(IllegalArgumentException.class, () -> { f.ensure.invokeExact(s); }) == c.failure, "same throwable");
            f.checkState(s,c,true,"failed copy untouched");
        }
        var s = f.fresh();
        f.state(s,null,true);
        fails(NullPointerException.class, () -> { f.ensure.invokeExact(s); });
        f.checkState(s,null,true,"null copy failure");
        f.state(s,null,false);
        f.ensure.invokeExact(s);
        f.checkState(s,null,false,"false branch no read");
        for (var value : List.of(Reference2ObjectMaps.unmodifiable(EMPTY),
                Reference2ObjectMaps.synchronize(EMPTY), new Reference2ObjectArrayMap<Object,Object>())) {
            var other = f.own(value);
            check(backing(other,"key") != ObjectArrays.EMPTY_ARRAY, "other empty source");
        }
    }
    private static void lifecycle(Fixture f) throws Throwable {
        Object s = f.fresh();
        f.checkState(s,EMPTY,true,"public constructor");
        check((Object)f.asPatch.invokeExact(s) == f.emptyData, "empty asPatch");
        var count = new int[1];
        if (f.subscriber != null) f.watch(s, () -> count[0]++);
        for (int i=0; i<2; i++) {
            f.restore.invokeExact(s, f.emptyData);
            if (f.subscriber != null) f.checkState(s, EMPTY, true, "FerriteCore restores canonical empty");
            else check(f.get(s) != EMPTY && f.get(s).isEmpty() && !f.cow.getBoolean(s), "normal empty");
        }
        Object key = new Object(), value = Optional.of("value");
        var foreign = new Reference2ObjectArrayMap<Object,Object>();
        foreign.put(key,value);
        Object data = (Object)f.patch.invoke(foreign);
        f.restore.invokeExact(s, data);
        var live = f.get(s);
        check(live != foreign && live.get(key) == value && !f.cow.getBoolean(s), "restore populated");
        var snapshot = (Object)f.asPatch.invokeExact(s);
        check(f.contents.get(snapshot) == live && f.cow.getBoolean(s), "asPatch shared");
        Object second = (Object)f.copy.invokeExact(s);
        f.checkState(s,live,true,"copy lhs");
        f.checkState(second,live,true,"copy rhs");
        f.restore.invokeExact(s, f.emptyData);
        check(f.get(s).isEmpty() && f.get(s) != live && f.get(second) == live && live.get(key) == value, "restore preserves snapshot");
        f.ensure.invokeExact(second);
        check(f.get(second) != live && f.get(second).get(key) == value, "second copy on write");
        f.get(second).clear();
        check(live.get(key) == value && foreign.get(key) == value && f.contents.get(snapshot) == live, "snapshot intact");
        if (f.subscriber == null) return;
        check(count[0] == 4, "one Lithium notification per restore");
        // Subscribers may replace the map, change ownership, or fail before any read.
        f.state(s,EMPTY,true);
        f.watch(s, () -> {
            f.checkState(s,EMPTY,true,"head runs before copy");
            f.state(s,foreign,true);
        });
        f.ensure.invokeExact(s);
        check(f.get(s) != foreign && f.get(s).get(key) == value, "read after replacement");
        f.state(s,foreign,true);
        f.watch(s, () -> f.state(s,EMPTY,true));
        f.ensure.invokeExact(s);
        check((backing(f.get(s),"key") == ObjectArrays.EMPTY_ARRAY) == f.optimized, "head makes empty");
        f.state(s,EMPTY,true);
        f.watch(s, () -> f.state(s,foreign,false));
        f.ensure.invokeExact(s);
        f.checkState(s,foreign,false,"head cancels copy");
        f.watch(s, () -> f.state(s,EMPTY,true));
        f.ensure.invokeExact(s);
        check(f.get(s) != EMPTY && f.get(s).isEmpty() && !f.cow.getBoolean(s), "head causes copy");
        var failure = new IllegalStateException("subscriber");
        var before = f.get(s);
        f.watch(s, () -> { throw failure; });
        check(fails(IllegalStateException.class, () -> { f.restore.invokeExact(s, data); }) == failure, "subscriber failure");
        f.checkState(s,before,false,"subscriber thrown before restore");
    }

    private static void reps(Fixture f, int mode, int n, Object reused,
                             Reference2ObjectMap<Object,Object> source) throws Throwable {
        for (int i = 0; i < n; i++) {
            switch (mode) {
                case 0 -> {
                    f.state(reused, EMPTY, true);
                    f.ensure.invokeExact(reused);
                }
                case 1 -> {
                    f.state(reused, source, true);
                    f.ensure.invokeExact(reused);
                }
                case 2 -> f.ensure.invokeExact(reused);
                case 3 -> {
                    f.restore.invokeExact(reused, f.emptyData);
                    f.restore.invokeExact(reused, f.emptyData);
                }
                default -> throw new AssertionError();
            }
            sink = reused;
        }
    }
    private static long allocated(Fixture f, int mode) throws Throwable {
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        check(bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled(), "allocation meter");
        var source = new Reference2ObjectArrayMap<Object,Object>();
        source.put(new Object(), new Object());
        var reused = f.fresh();
        if (mode == 2) f.ensure.invokeExact(reused);
        reps(f, mode, 3000, reused, source);
        int count = 10000;
        long[] samples = new long[5];
        for (int k = 0; k < samples.length; k++) {
            long start = bean.getCurrentThreadAllocatedBytes();
            reps(f, mode, count, reused, source);
            samples[k] = bean.getCurrentThreadAllocatedBytes() - start;
        }
        Arrays.sort(samples);
        return Math.round((double)samples[2]/count);
    }
    private static void measurement(Fixture base, Fixture changed, int mode, String name, int expected) throws Throwable {
        long before = allocated(base, mode), after = allocated(changed, mode);
        System.out.printf("alloc %s median_5x10000 bytes/op base=%d changed=%d saved=%d%n",name,before,after,before-after);
        check(before-after == expected, "allocation delta " + name);
    }

    public static void main(String[] args) throws Throwable {
        check(EmptyMapPatch.available(), "pins");
        System.out.println("verified JDK=" + Runtime.version() + " constructor=(" + REF + ")V");
        singleton();
        negative();
        System.out.println("rejected=" + rejected + " all rejected without partial modification");
        int pairs = 0;
        for (int mode : new int[]{0,1,2,ATM_LAYOUT}) for (int style : new int[]{0,1,2,3,4}) {
            int flags = style == 0 ? 0 : style >= 3 ? ClassReader.SKIP_FRAMES : ClassReader.EXPAND_FRAMES;
            int writer = style >= 2 ? ClassWriter.COMPUTE_FRAMES : 0;
            var a = new Fixture(false,mode,flags,writer);
            var b = new Fixture(true,mode,flags,style == 4 ? 0 : writer);
            for (var f : List.of(a,b)) {
                mutable(f);
                fallback(f);
                lifecycle(f);
            }
            pairs++;
            if (style == 1 && args.length > 0 && args[0].equals("measure")) {
                if (mode == 0) {
                    measurement(a,b,0,"empty-cow",32);
                    measurement(a,b,1,"nonempty-cow",0);
                    measurement(a,b,2,"cow-false",0);
                }
                if (mode == 1) measurement(a,b,3,"two-empty-restores-with-Lithium-and-FerriteCore",64);
                if (mode == ATM_LAYOUT) measurement(a,b,3,"two-empty-restores-ATM10-public-cow",64);
            }
        }
        singleton();
        long hits=dev.fastdfu.Stats.EMPTY_MAP.count();
        check((hits>0)==Boolean.getBoolean("fastdfucodecs.diagnostics"),"Unexpected empty singleton diagnostics");
        System.out.printf("ok pairs=%d checks=%d compressed/expanded/recomputed/skipFrames bare/Lithium/FerriteCore/nullCallback/ATM10 hits=%d%n", pairs,assertions,hits);
    }
}

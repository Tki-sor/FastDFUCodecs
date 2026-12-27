import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import dev.fastdfu.StationWork;
import dev.fastdfu.transform.RadioPatch;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Offline test. Use JDK 21 with the NeoForge 1.21.1 legacy classpath (ASM, ASM Tree,
 * ASM Commons, Gson and DFU), the mod JAR, and the Ad Astra and Resourceful Lib JARs.
 * The transformed class runs with synthetic I/O, item records and bootstrap only.
 */
class CheckRadio extends ClassLoader {
    private static final String MAIN = "earth/terrarium/adastra/AdAstra";
    private static final String LOADER = "earth/terrarium/adastra/common/utils/radio/StationLoader";
    private static final String WEB = "com/teamresourceful/resourcefullib/common/utils/WebUtils";
    private static final String IO = Type.getInternalName(Fixture.class);
    private static final String JSON = "()Lcom/google/gson/JsonObject;";
    private final Method init, get, has;

    public record Station(String url) {
        public static final Codec<Station> CODEC = Codec.STRING.xmap(Station::new, Station::url);
    }

    public static final class Fixture {
        static final AtomicInteger reads = new AtomicInteger(), web = new AtomicInteger();
        static CountDownLatch entered, release;
        static volatile Thread reading, fetching;
        static volatile RuntimeException error;
        static boolean local, noResponse;
        static void reset() {
            reads.set(0); web.set(0);
            reading = fetching = null;
            local = noResponse = false;
            error = null;
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }
        static JsonObject json(String value) {
            var result = new JsonObject();
            var array = new com.google.gson.JsonArray();
            array.add(value);
            result.add("stations", array);
            return result;
        }
        public static JsonObject local() {
            reading = Thread.currentThread();
            reads.incrementAndGet();
            return local ? json("local") : null;
        }
        public static JsonObject getJson(String ignored) throws Exception {
            fetching = Thread.currentThread();
            int i = web.incrementAndGet();
            entered.countDown();
            check(release.await(10, TimeUnit.SECONDS), "test release timeout");
            if (error != null) throw error;
            return noResponse ? null : json("remote" + i);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(ClassNode node) {
        try { RadioPatch.apply(node); throw new AssertionError("expected guard rejection"); }
        catch (IllegalStateException expected) {}
    }

    private CheckRadio(int flags) throws Exception {
        Fixture.reset();
        var node = new ClassNode();
        new ClassReader(LOADER).accept(node, flags);
        RadioPatch.apply(node);
        reject(node);
        // No original network call can be resolved by this test loader.
        var out = new ClassWriter(0);
        var remap = new ClassRemapper(out, new SimpleRemapper(Map.of(
            WEB, IO, LOADER.replace("StationLoader", "StationInfo"), Type.getInternalName(Station.class))));
        int webCalls = 0;
        for (var m : node.methods) {
            if (m.name.equals("readLocalStations")) {
                m.instructions.clear();
                m.tryCatchBlocks.clear();
                m.localVariables = null;
                m.visitMethodInsn(INVOKESTATIC, IO, "local", JSON, false);
                m.visitInsn(ARETURN);
            }
            for (var op : m.instructions)
                if (op instanceof MethodInsnNode call && call.owner.equals(WEB)) webCalls++;
        }
        check(webCalls == 1, "one original request");
        node.accept(remap);

        var app = new ClassWriter(0);
        app.visit(V21, ACC_PUBLIC, MAIN, null, "java/lang/Object", null);
        var entry = app.visitMethod(ACC_PUBLIC | ACC_STATIC, "init", "()V", null, null);
        entry.visitCode();
        entry.visitMethodInsn(INVOKESTATIC, LOADER, "init", "()V", false);
        entry.visitInsn(RETURN);
        entry.visitMaxs(0, 0);
        entry.visitEnd();
        app.visitEnd();
        // Fresh worker state per case, just as in an independent game launch.
        try (var in = StationWork.class.getResourceAsStream("StationWork.class")) { define(in.readAllBytes()); }
        var type = define(out.toByteArray());
        init = define(app.toByteArray()).getMethod("init");
        get = type.getMethod("stations");
        has = type.getMethod("hasStation", String.class);
    }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.equals(WEB.replace('/', '.'))) throw new ClassNotFoundException("network forbidden in test");
        return super.loadClass(name, resolve);
    }

    private Class<?> define(byte[] bytes) { return defineClass(null, bytes, 0, bytes.length); }
    private List<?> list() throws Exception { return (List<?>) get.invoke(null); }
    private boolean has(String name) throws Exception { return (Boolean) has.invoke(null, name); }

    private void start() throws Exception {
        var task = new FutureTask<>(() -> init.invoke(null));
        var worker = Thread.ofPlatform().daemon().name("modloading-worker-0").start(task);
        task.get(5, TimeUnit.SECONDS);
        check(Fixture.reading == worker && Fixture.reads.get() == 1, "local read must stay on caller");
    }

    private void remote(boolean waitForReload) throws Exception {
        start();
        check(Fixture.entered.await(5, TimeUnit.SECONDS), "async job started");
        check(Fixture.reading != Fixture.fetching && Fixture.fetching.isDaemon(), "remote branch thread");
        var reader = new FutureTask<>(() -> {
            if (waitForReload) init.invoke(null);
            else { list(); check(Thread.currentThread().isInterrupted(), "interrupt not restored"); }
            return null;
        });
        var t = Thread.ofPlatform().daemon().start(reader);
        var other = new FutureTask<>(() -> has("remote1"));
        if (!waitForReload) Thread.ofPlatform().daemon().start(other);
        if (!waitForReload) t.interrupt();
        try {
            reader.get(100, TimeUnit.MILLISECONDS);
            throw new AssertionError("published before completion");
        } catch (TimeoutException expected) {
            check(!other.isDone() && Fixture.reads.get() == 1, "concurrent access");
        } finally { Fixture.release.countDown(); }
        reader.get(5, TimeUnit.SECONDS);
        if (!waitForReload) check(other.get(5, TimeUnit.SECONDS), "hasStation visibility");
        int requests = waitForReload ? 2 : 1;
        check(Fixture.web.get() == requests && has("remote" + requests), "requests");
        List<?> old = list();
        Fixture.noResponse = true;
        init.invoke(null);
        check(Fixture.fetching == Thread.currentThread() && Fixture.web.get() == requests + 1, "synchronous reload");
        check(old == list() && has("remote" + requests), "null response retains list");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("absent")) {
            check(!RadioPatch.available(), "missing or modified optional classes");
            System.out.println("Optional radio target absent or changed, skipped");
            return;
        }
        check(RadioPatch.available(), "supply the two pinned mod JARs on the classpath");
        var modified = new ClassNode();
        new ClassReader(LOADER).accept(modified, 0);
        modified.methods.getFirst().instructions.insert(new InsnNode(NOP));
        reject(modified);
        new CheckRadio(0).remote(false);
        new CheckRadio(ClassReader.EXPAND_FRAMES).remote(true);
        var local = new CheckRadio(0);
        Fixture.local = true;
        local.start();
        check(local.has("local") && Fixture.web.get() == 0, "local path");
        var configured = new CheckRadio(0);
        System.setProperty("adastra.stations", "configured");
        try {
            Fixture.release.countDown();
            configured.start();
            check(Fixture.fetching == Fixture.reading && configured.has("remote1"), "configured fallback");
        } finally { System.clearProperty("adastra.stations"); }
        var failing = new CheckRadio(0);
        Fixture.error = new IllegalArgumentException("expected test failure");
        Fixture.release.countDown();
        failing.start();
        try { failing.list(); throw new AssertionError("lost async error"); }
        catch (InvocationTargetException expected) { check(expected.getCause() == Fixture.error, "wrong exception"); }
        System.out.println("Radio offline checks passed: bytecode guards, first remote, getters, reload, null, local, error");
    }
}

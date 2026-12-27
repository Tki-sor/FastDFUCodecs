import dev.fastdfu.Stats;
import dev.fastdfu.transform.JsonPatch;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;

import static org.objectweb.asm.Opcodes.*;

/** java -Dfastdfucodecs.diagnostics=true -cp <mod+asm+asm-tree> scripts/Check-Json.java <game.jar> ...
 *  Split NeoForge 1.21.1 server: supply "neoforge-server.jar::minecraft-srg.jar" as one argument. */
class CheckJson extends ClassLoader {
    private static final String RES = "net/minecraft/server/packs/resources/";

    CheckJson() { super(CheckJson.class.getClassLoader()); }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Provide at least one game JAR");
        for (String arg : args) {
            String[] paths = arg.split("::", 2);
            Path path = Path.of(paths[0]);
            try (var jar = new JarFile(path.toFile(), false);
                 var srg = paths.length == 2 ? new JarFile(Path.of(paths[1]).toFile(), false) : null) {
                boolean mapped = jar.getEntry("net/minecraft/class_3298.class") != null;
                String resource = mapped ? "net/minecraft/class_3298" : RES + "Resource";
                var sourceJar = srg != null && jar.getEntry(resource + ".class") == null ? srg : jar;
                var source = read(sourceJar, resource);
                boolean legacy = source.version == V21;
                var callers = new ArrayList<>(mapped
                    ? List.of("net/minecraft/class_4309", "net/minecraft/class_3503", "net/minecraft/class_7655")
                    : List.of(RES + "SimpleJsonResourceReloadListener", "net/minecraft/tags/TagLoader"));
                if (legacy && !mapped) callers.add("net/minecraft/resources/RegistryDataLoader");
                String readName = mapped ? "method_43039" : "openAsReader";
                String openName = mapped ? "method_14482" : "open";
                for (String name : List.of(readName, openName)) {
                    var invalid = read(sourceJar, resource);
                    method(invalid, name).instructions.insert(new InsnNode(NOP));
                    reject(invalid);
                }
                JsonPatch.apply(source);
                reject(roundTrip(source));
                for (String caller : callers) {
                    var node = read(jar, caller);
                    int count = 0;
                    for (var m : node.methods) for (var op : m.instructions) {
                        if (!(op instanceof MethodInsnNode call && call.name.equals(readName) && call.owner.equals(resource)))
                            continue;
                        // Alter one site at a time, including either of the paired NeoForge methods.
                        var nop = new InsnNode(NOP);
                        m.instructions.insert(call, nop);
                        reject(roundTrip(node));
                        m.instructions.remove(nop);
                        count++;
                    }
                    JsonPatch.apply(node);
                    var patched = roundTrip(node);
                    reject(patched);
                    int redirects = 0;
                    for (var m : patched.methods) for (var op : m.instructions)
                        if (op instanceof MethodInsnNode call && call.name.equals("fastdfu$readJson")
                                && call.owner.equals(caller)) redirects++;
                    if (count == 0 || count != redirects) throw new AssertionError("JSON site count");
                    for (boolean installed : List.of(true, false))
                        new CheckJson().exercise(source, method(patched, "fastdfu$readJson"), readName, openName, installed);
                    System.out.println(path.getFileName() + " " + caller + " JSON reader verified sites=" + redirects);
                }
            }
        }
    }

    private static ClassNode read(JarFile jar, String name) throws IOException {
        var entry = jar.getJarEntry(name + ".class");
        if (entry == null) throw new IllegalArgumentException("Missing " + name);
        try (var in = jar.getInputStream(entry)) {
            var node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG);
            return node;
        }
    }

    private static ClassNode roundTrip(ClassNode node) {
        var writer = new ClassWriter(0);
        node.accept(writer);
        var check = new ClassNode();
        new ClassReader(writer.toByteArray()).accept(check, 0);
        return check;
    }

    private static MethodNode method(ClassNode node, String name) {
        var matches = node.methods.stream().filter(m -> m.name.equals(name)).toList();
        if (matches.size() != 1) throw new AssertionError(name);
        return matches.getFirst();
    }

    private static void reject(ClassNode node) {
        try {
            JsonPatch.apply(node);
            throw new AssertionError("Accepted invalid or duplicate patch");
        } catch (IllegalStateException expected) {
            // An unknown shape must never be installed.
        }
    }

    private Class<?> define(ClassWriter writer) {
        writer.visitEnd();
        byte[] bytes = writer.toByteArray();
        return defineClass(null, bytes, 0, bytes.length);
    }

    private static ClassWriter fixture(String name, String parent, String... interfaces) {
        var writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC, name, null, parent, interfaces);
        var init = writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, parent, "<init>", "()V", false);
        init.visitInsn(RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
        return writer;
    }

    // Verify the actual generated methods in isolation, without bootstrapping a server.
    private void exercise(ClassNode source, MethodNode bridge, String read, String open, boolean installed) throws Exception {
        String name = source.name;
        var resource = fixture(name, "java/lang/Object", installed ? new String[] {"dev/fastdfu/JsonSource"} : new String[0]);
        resource.visitField(ACC_PUBLIC, "input", "Ljava/io/InputStream;", null, null).visitEnd();
        var stream = resource.visitMethod(ACC_PUBLIC, open, "()Ljava/io/InputStream;", null, null);
        stream.visitCode();
        stream.visitVarInsn(ALOAD, 0);
        stream.visitFieldInsn(GETFIELD, name, "input", "Ljava/io/InputStream;");
        stream.visitInsn(ARETURN);
        stream.visitMaxs(1, 1);
        stream.visitEnd();
        method(source, read).accept(resource);
        if (installed) method(source, "fastdfu$openJson").accept(resource);
        Class<?> base = define(resource);
        var child = fixture("check/Derived", name);
        var override = child.visitMethod(ACC_PUBLIC, read, "()Ljava/io/BufferedReader;", null, null);
        override.visitCode();
        override.visitInsn(ACONST_NULL);
        override.visitInsn(ARETURN);
        override.visitMaxs(1, 1);
        override.visitEnd();
        Class<?> derived = define(child);
        var consumer = fixture("check/Caller", "java/lang/Object");
        bridge.access = ACC_PUBLIC | ACC_STATIC;
        bridge.accept(consumer);
        var call = define(consumer).getMethod(bridge.name, base);
        long before = Stats.JSON_READER.count();
        Object target = base.getConstructor().newInstance();
        String data = "{\"x\":\"" + "中".repeat(1022) + "🧊".repeat(1600) + "\"}";
        var in = new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)) {
            int closed;
            @Override public void close() { closed++; }
        };
        base.getField("input").set(target, in);
        try (var reader = (BufferedReader) call.invoke(null, target)) {
            if (!data.equals(reader.readLine()) || reader.read() != -1) throw new AssertionError("UTF-8 contents");
        }
        if (in.closed != 1) throw new AssertionError("Reader did not close once");
        if (call.invoke(null, derived.getConstructor().newInstance()) != null) throw new AssertionError("Override bypassed");
        if (Stats.JSON_READER.count() != before + (installed ? 1 : 0)) throw new AssertionError("Wrong optimized open count");
    }
}

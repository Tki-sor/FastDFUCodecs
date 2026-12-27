package dev.fastdfu.verify;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.JarFile;

import static org.objectweb.asm.Opcodes.*;

/** Static coverage of direct primitive products. No Minecraft classes are loaded or executed. */
public final class ScanFactories {
    private static final String DF = "com/mojang/datafixers/", S = "com/mojang/serialization/";
    private static final String APP = "L" + DF + "kinds/App;", FN = "Ljava/util/function/Function;";
    private static final String RCB = S + "codecs/RecordCodecBuilder", PRIM = S + "codecs/PrimitiveCodec";
    private static final Set<String> PRIMITIVES = Set.of("BOOL", "BYTE", "SHORT", "INT", "LONG", "FLOAT", "DOUBLE", "STRING");
    private final int arity;
    private final String product, function, applyDescriptor;

    ScanFactories(int arity) {
        this.arity = arity;
        product = DF + "Products$P" + arity;
        function = "L" + DF + "util/Function" + arity + ";";
        applyDescriptor = "(L" + DF + "kinds/Applicative;" + function + ")" + APP;
    }

    public static void main(String[] args) throws IOException, NoSuchAlgorithmException {
        if (args.length == 0) throw new IllegalArgumentException("ScanFactories <named-minecraft.jar> [...]");
        var scanner = new ScanFactories(4);
        for (String arg : args) {
            Path path = Path.of(arg);
            if (Files.isDirectory(path)) scanner.scanMods(path);
            else scanner.scan(path);
        }
    }

    private void scanMods(Path dir) throws IOException {
        List<Path> jars;
        try (var entries = Files.list(dir)) {
            jars = entries.filter(p -> p.getFileName().toString().endsWith(".jar") && Files.isRegularFile(p)).sorted().toList();
        }
        var sites = new ArrayList<String>();
        int count = 0;
        for (Path file : jars) count += inspect(file, false, sites);
        System.out.printf(Locale.ROOT, "Top-level mod jars %d. Direct primitive P%d sites %d/%d%n",
                jars.size(), arity, sites.size(), count);
        sites.stream().sorted().forEach(System.out::println);
    }

    void scan(Path path) throws IOException, NoSuchAlgorithmException {
        var sha = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(path), sha)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        var sites = new ArrayList<String>();
        int count = inspect(path, true, sites);
        if (count == 0) throw new IllegalArgumentException("No named net/minecraft P" + arity + " sites in " + path);
        System.out.printf(Locale.ROOT, "%s SHA-256 %s%nDirect primitive P%d sites %d/%d (%.2f%%)%n",
            path.getFileName(), HexFormat.of().formatHex(sha.digest()), arity, sites.size(), count, sites.size() * 100.0 / count);
        sites.stream().sorted().forEach(System.out::println);
    }

    private int inspect(Path path, boolean minecraft, List<String> sites) throws IOException {
        int count = 0;
        try (var jar = new JarFile(path.toFile(), false)) {
            for (var entry : Collections.list(jar.entries())) {
                if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF/")) continue;
                if (minecraft && !entry.getName().startsWith("net/minecraft/")) continue;
                ClassReader reader;
                try (var in = jar.getInputStream(entry)) {
                    reader = new ClassReader(in);
                }
                if (!referencesProduct(reader)) continue;
                var node = new ClassNode();
                reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                for (MethodNode method : node.methods) {
                    for (var op : method.instructions) {
                        if (!(op instanceof MethodInsnNode call && call.owner.equals(product) && call.name.equals("apply"))) continue;
                        count++;
                        if (!call.desc.equals(applyDescriptor)) continue;
                        List<String> fields = directFields(call);
                        if (!fields.isEmpty()) sites.add(node.name + "." + method.name + " " + fields);
                    }
                }
            }
        }
        return count;
    }

    // Most game classes do not mention this product. Avoid building instruction trees for them.
    private boolean referencesProduct(ClassReader reader) {
        final int classTag = 7; // JVMS 4.4.1 CONSTANT_Class
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset != 0 && reader.readByte(offset - 1) == classTag
                && product.equals(reader.readUTF8(offset, buffer))) return true;
        }
        return false;
    }

    // Match adjacent producer instructions only. Do not infer a codec through locals, wrappers or helper calls.
    private List<String> directFields(MethodInsnNode apply) {
        if (!(apply.getPrevious() instanceof InvokeDynamicInsnNode fn && fn.desc.equals("()" + function)
            && fn.getPrevious() instanceof VarInsnNode load && load.getOpcode() == ALOAD
            && load.getPrevious() instanceof MethodInsnNode group && group.owner.equals(RCB + "$Instance")
            && group.name.equals("group") && group.desc.equals("(" + APP.repeat(arity) + ")L" + product + ";"))) {
            return List.of();
        }
        var fields = new ArrayList<String>();
        AbstractInsnNode cursor = group.getPrevious();
        for (int i = 0; i < arity; i++) {
            if (!(cursor instanceof MethodInsnNode getter && getter.owner.equals(S + "MapCodec")
                && getter.name.equals("forGetter") && getter.desc.equals("(" + FN + ")L" + RCB + ";")
                && getter.getPrevious() instanceof InvokeDynamicInsnNode access && access.desc.equals("()" + FN)
                && access.getPrevious() instanceof MethodInsnNode field && field.owner.equals(PRIM)
                && field.name.equals("fieldOf") && field.desc.equals("(Ljava/lang/String;)L" + S + "MapCodec;")
                && field.getPrevious() instanceof LdcInsnNode key && key.cst instanceof String
                && key.getPrevious() instanceof FieldInsnNode codec && codec.getOpcode() == GETSTATIC
                && codec.owner.equals(S + "Codec") && PRIMITIVES.contains(codec.name))) {
                return List.of();
            }
            fields.addFirst(key.cst + "=" + codec.name);
            cursor = codec.getPrevious();
        }
        return cursor instanceof VarInsnNode start && start.getOpcode() == ALOAD && start.var == load.var
            ? fields : List.of();
    }
}

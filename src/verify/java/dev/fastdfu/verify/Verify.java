package dev.fastdfu.verify;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.objectweb.asm.Opcodes.*;

/** Build-only. Reads the resolved artifact without defining any DFU class in the build JVM. */
public final class Verify {
    private static final Map<String, String> HASHES = Map.of(
        "8.0.16", "ffc138bc2596c291781b0d5e211ccac51f0f2345f27fc2742f335cedf7e2870d",
        "9.0.19", "9653a39cf5c4853cc98628d902dcb23ffeb2755122ecc563bde38c8f60c0b61e",
        "11.0.22", "64f8da47cad7238108239785eaf15368db9e621ce78b2add3eb0a9adb7cd101e"
    );
    private static final String DF = "com/mojang/datafixers/", SER = "com/mojang/serialization/";
    private static final String APP = DF + "kinds/App", APPLICATIVE = DF + "kinds/Applicative";
    private static final String P4 = DF + "Products$P4", F4 = DF + "util/Function4";
    private static final String RCB = SER + "codecs/RecordCodecBuilder", INSTANCE = RCB + "$Instance";
    private static final String RESULT = SER + "DataResult", RI = RESULT + "$Instance", SUCCESS = RESULT + "$Success";
    private static final String LIFE = SER + "Lifecycle", CODEC = SER + "Codec", DECODER = SER + "Decoder";
    private static final String MAP = SER + "MapCodec", MD = SER + "MapDecoder", ME = SER + "MapEncoder";
    private static final String OPS = SER + "DynamicOps", LIKE = SER + "MapLike";
    private static final String OBJ = "java/lang/Object", STR = "java/lang/String", OPT = "java/util/Optional";
    private static final String FN = "java/util/function/Function", BI = "java/util/function/BiFunction";
    private static final String SUP = "java/util/function/Supplier";
    private static final String DECODE = desc(RESULT, OPS, LIKE), AP4 = desc(APP, APP, APP, APP, APP, APP);
    private static final String BUILDER_CTOR = desc("V", FN, FN, MD), SUCCESS_CTOR = desc("V", OBJ, LIFE);

    private final JarFile jar;
    private final Map<String, ClassNode> classes = new HashMap<>();
    private final Map<String, String> classHashes = new TreeMap<>();
    private final StringBuilder evidence = new StringBuilder();

    private Verify(JarFile jar) {
        this.jar = jar;
    }

    /** For offline JFR analysis only. This does not authorize a runtime target. */
    static String ap3Decoder(Path jarPath) throws IOException {
        require(HASHES.containsValue(hash(Files.readAllBytes(jarPath))), "unknown analysis artifact");
        try (var jar = new JarFile(jarPath.toFile())) {
            var check = new Verify(jar);
            String signature = desc(APP, APP, APP, APP, APP);
            String owner = constructed(check.method(INSTANCE, "ap3", signature), desc("V", INSTANCE, RCB, RCB, RCB, RCB));
            String read = call(MD, "decode", DECODE);
            calls(check.method(owner, "decode", DECODE), call(RESULT, "instance", desc(RI)), read, read, read, read,
                call(RI, "ap3", signature), call(RESULT, "unbox", desc(RESULT, APP)));
            return owner.replace('/', '.');
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 3) throw new IllegalArgumentException("Verify <dfu-version> <dfu.jar> <output-directory>");
        Path jarPath = Path.of(args[1]);
        Path out = Path.of(args[2]);
        String hash = hash(Files.readAllBytes(jarPath));
        String id = "com.mojang:datafixerupper:" + args[0];
        require(hash.equals(HASHES.get(args[0])), id + " not approved, SHA-256 " + hash);
        try (var jar = new JarFile(jarPath.toFile())) {
            var check = new Verify(jar);
            check.evidence.append(id).append("\nSHA-256 ").append(hash).append('\n');
            check.factories();
            String decoder = check.decoder();
            check.combine();
            Files.createDirectories(out);
            var hashes = new StringBuilder();
            check.classHashes.forEach((name, sha) -> hashes.append(name).append('=').append(sha).append('\n'));
            Files.writeString(out.resolve("classes.properties"), hashes);
            Files.writeString(out.resolve("evidence.txt"), check.evidence);
            Files.writeString(out.resolve("decoder.txt"), decoder + "\n");
            System.out.println(id + " verified " + decoder + ".decode -> " + RI + ".ap4");
        }
    }

    private void factories() throws IOException {
        String build = call(RCB, "build", desc(MAP, APP));
        String instance = call(RCB, "instance", desc(INSTANCE));
        String apply = call(FN, "apply", desc(OBJ, OBJ));
        calls(method(RCB, "create", desc(CODEC, FN)), instance, apply, build, call(MAP, "codec", desc(CODEC)));
        calls(method(RCB, "mapCodec", desc(MAP, FN)), instance, apply, build);
        String root = constructed(method(RCB, "build", desc(MAP, APP)), desc("V", RCB));
        calls(method(root, "decode", DECODE), call(MD, "decode", DECODE));

        calls(method(CODEC, "fieldOf", desc(MAP, STR)),
            call(SER + "Encoder", "fieldOf", desc(ME, STR)), call(DECODER, "fieldOf", desc(MD, STR)),
            call(MAP, "of", desc(MAP, ME, MD, SUP)));
        String fieldMap = constructed(method(MAP, "of", desc(MAP, ME, MD, SUP)), desc("V", ME, MD, SUP));
        calls(method(fieldMap, "decode", DECODE), call(MD, "decode", DECODE));
        String fieldDecoder = constructed(method(DECODER, "fieldOf", desc(MD, STR)), desc("V", STR, DECODER));
        calls(method(fieldDecoder, "decode", DECODE), call(LIKE, "get", desc(OBJ, STR)),
            call(RESULT, "error", desc(RESULT, SUP)), call(DECODER, "parse", desc(RESULT, OPS, OBJ)));
        calls(method(MAP, "forGetter", desc(RCB, FN)), call(RCB, "of", desc(RCB, FN, MAP)));
        calls(method(RCB, "of", desc(RCB, FN, MAP)), call(RCB, "<init>", BUILDER_CTOR));

        calls(method(P4, "apply", desc(APP, APPLICATIVE, F4)),
            call(APPLICATIVE, "point", desc(APP, OBJ)), call(P4, "apply", desc(APP, APPLICATIVE, APP)));
        MethodNode p4 = method(P4, "apply", desc(APP, APPLICATIVE, APP));
        calls(p4, call(APPLICATIVE, "ap4", AP4));
        require(fields(p4, GETFIELD, P4).equals(List.of("t1", "t2", "t3", "t4")), "P4 field order");
        calls(method(INSTANCE, "point", desc(APP, OBJ)), call(RCB, "point", desc(RCB, OBJ)));
        calls(method(RCB, "point", desc(RCB, OBJ)), call(DECODER, "unit", desc(MD, OBJ)),
            call(RCB, "<init>", BUILDER_CTOR));
        calls(method(DECODER, "unit", desc(MD, OBJ)), call(DECODER, "unit", desc(MD, SUP)));
        String unit = constructed(method(DECODER, "unit", desc(MD, SUP)), desc("V", SUP));
        calls(method(unit, "decode", DECODE), call(SUP, "get", desc(OBJ)), call(RESULT, "success", desc(RESULT, OBJ)));
        calls(method(RESULT, "success", desc(RESULT, OBJ)), call(LIFE, "experimental", desc(LIFE)),
            call(RESULT, "success", desc(RESULT, OBJ, LIFE)));
        calls(method(RESULT, "success", desc(RESULT, OBJ, LIFE)), call(SUCCESS, "<init>", SUCCESS_CTOR));
    }

    /** Resolve the decoder by the constructor in Instance.ap4, then match its reads to constructor locals. */
    private String decoder() throws IOException {
        require((method(MD, "decode", DECODE).access & ACC_ABSTRACT) != 0, "MapDecoder.decode signature");
        require(RCB.equals(type(INSTANCE).nestHostClass) && type(RCB).nestMembers.contains(INSTANCE),
            "Instance must be able to read the private builder decoder");
        require(type(RCB).fields.stream().filter(f -> f.name.equals("decoder") && f.desc.equals(ref(MD))
            && (f.access & (ACC_PRIVATE | ACC_FINAL | ACC_STATIC)) == (ACC_PRIVATE | ACC_FINAL)).count() == 1,
            "builder must have an immutable decoder");
        MethodNode ap4 = method(INSTANCE, "ap4", AP4);
        String ctor = desc("V", INSTANCE, RCB, RCB, RCB, RCB, RCB);
        String name = constructed(ap4, ctor);
        require(type(name).superName.equals(MD + "$Implementation"), "ap4 decoder superclass");
        String unbox = call(RCB, "unbox", desc(RCB, APP));
        calls(ap4, unbox, unbox, unbox, unbox, unbox, call(name, "<init>", ctor), call(RCB, "<init>", BUILDER_CTOR));
        MethodNode init = method(name, "<init>", ctor);
        List<String> captures = new ArrayList<>();
        for (FieldInsnNode write : ops(init, FieldInsnNode.class).toList()) {
            if (write.getOpcode() == PUTFIELD && write.owner.equals(name) && write.desc.equals(ref(RCB))) {
                require(write.getPrevious() instanceof VarInsnNode local && local.getOpcode() == ALOAD
                    && local.var == captures.size() + 2, "ap4 decoder capture order");
                captures.add(write.name);
            }
        }
        MethodNode decode = method(name, "decode", DECODE);
        require(captures.size() == 5 && new HashSet<>(captures).size() == 5
            && fields(decode, GETFIELD, name).equals(captures), "ap4 decoder reads");
        require(fields(decode, GETFIELD, RCB).equals(Collections.nCopies(5, "decoder")), "builder decoder reads");
        String read = call(MD, "decode", DECODE);
        calls(decode, call(RESULT, "instance", desc(RI)), read, read, read, read, read,
            call(RI, "ap4", AP4), call(RESULT, "unbox", desc(RESULT, APP)));
        for (MethodInsnNode op : ops(decode, MethodInsnNode.class).toList()) {
            if (op.name.equals("decode")) {
                require(op.getPrevious() instanceof VarInsnNode input && input.var == 2 && input.getOpcode() == ALOAD
                    && input.getPrevious() instanceof VarInsnNode ops && ops.var == 1 && ops.getOpcode() == ALOAD,
                    "decode must receive the original ops and input");
            }
            if (op.name.equals("ap4")) require(op.getOpcode() == INVOKEVIRTUAL, "ap4 invocation");
        }
        return name;
    }

    private void combine() throws IOException {
        require(type(RI).interfaces.equals(List.of(APPLICATIVE))
            && type(RI).methods.stream().noneMatch(m -> m.name.equals("ap4")), "DataResult.Instance overrides ap4");
        MethodNode ap4 = method(APPLICATIVE, "ap4", AP4);
        String ap2 = call(APPLICATIVE, "ap2", desc(APP, APP, APP, APP));
        calls(ap4, call(APPLICATIVE, "map", desc(APP, FN, APP)), ap2, ap2);
        Handle curry = function4Lambda(ap4, desc(BI));
        require(curry.getName().equals("curry2"), "ap4 must map Function4.curry2");
        // Resolve both synthetic methods from the actual LambdaMetafactory arguments.
        Handle first = function4Lambda(method(F4, curry.getName(), curry.getDesc()), desc(BI, OBJ, OBJ));
        Handle last = function4Lambda(method(F4, first.getName(), first.getDesc()), desc(OBJ, OBJ, OBJ, OBJ, OBJ));
        calls(method(F4, last.getName(), last.getDesc()), call(F4, "apply", desc(OBJ, OBJ, OBJ, OBJ, OBJ)));
        calls(method(RI, "map", desc(APP, FN, APP)), call(RESULT, "unbox", desc(RESULT, APP)),
            call(RESULT, "map", desc(RESULT, FN)));
        MethodNode map = method(SUCCESS, "map", desc(RESULT, FN));
        calls(map, call(FN, "apply", desc(OBJ, OBJ)), call(SUCCESS, "<init>", SUCCESS_CTOR));
        require(fields(map, GETFIELD, SUCCESS).equals(List.of("value", "lifecycle")), "Success.map lifecycle");
        calls(method(SUCCESS, "<init>", SUCCESS_CTOR), call("java/lang/Record", "<init>", "()V"));
        calls(method(SUCCESS, "result", desc(OPT)), call(OPT, "of", desc(OPT, OBJ)));
        fastPath(2, BI, desc(APP, APP, APP, APP), desc(OBJ, OBJ, OBJ));
        fastPath(3, DF + "util/Function3", desc(APP, APP, APP, APP, APP), desc(OBJ, OBJ, OBJ, OBJ));
        MethodNode add = method(LIFE, "add", desc(LIFE, LIFE));
        calls(add);
        require(fields(add, GETSTATIC, LIFE).equals(List.of("EXPERIMENTAL", "EXPERIMENTAL", "EXPERIMENTAL", "STABLE"))
            && fields(add, GETFIELD, LIFE + "$Deprecated").equals(List.of("since", "since"))
            && ops(add, JumpInsnNode.class).map(AbstractInsnNode::getOpcode).toList()
                .equals(List.of(IF_ACMPEQ, IF_ACMPNE, IFEQ, IFEQ, IF_ICMPGE, IFEQ)), "Lifecycle.add precedence");
    }

    private void fastPath(int arity, String function, String signature, String apply) throws IOException {
        var expected = new ArrayList<String>();
        String result = call(RESULT, "result", desc(OPT));
        for (int i = 0; i <= arity; i++) expected.add(call(RESULT, "unbox", desc(RESULT, APP)));
        for (int i = 0; i <= arity; i++) {
            expected.add(result);
            expected.add(call(OPT, "isPresent", "()Z"));
        }
        for (int i = 0; i <= arity; i++) {
            expected.add(result);
            expected.add(call(OPT, "get", desc(OBJ)));
        }
        expected.add(call(function, "apply", apply));
        String life = call(RESULT, "lifecycle", desc(LIFE));
        expected.add(life);
        for (int i = 0; i < arity; i++) {
            expected.add(life);
            expected.add(call(LIFE, "add", desc(LIFE, LIFE)));
        }
        expected.add(call(SUCCESS, "<init>", SUCCESS_CTOR));
        expected.add(call(APPLICATIVE, "ap" + arity, signature));
        calls(method(RI, "ap" + arity, signature), expected.toArray(String[]::new));
    }

    private ClassNode type(String name) throws IOException {
        if (classes.containsKey(name)) return classes.get(name);
        var entry = jar.getJarEntry(name + ".class");
        require(entry != null, "missing " + name);
        try (var stream = jar.getInputStream(entry)) {
            byte[] bytes = stream.readAllBytes();
            var node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            require(node.name.equals(name), "incorrect class name " + name);
            classes.put(name, node);
            classHashes.put(name, hash(bytes));
            return node;
        }
    }

    private MethodNode method(String owner, String name, String descriptor) throws IOException {
        var methods = type(owner).methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(descriptor)).toList();
        String id = call(owner, name, descriptor);
        require(methods.size() == 1, id + " expected one declaration, got " + methods.size());
        MethodNode method = methods.getFirst();
        evidence.append('\n').append(id).append('\n');
        for (var op : method.instructions) {
            if (op instanceof MethodInsnNode m) evidence.append("  call ").append(call(m.owner, m.name, m.desc)).append('\n');
            if (op instanceof FieldInsnNode f) evidence.append("  field ").append(f.owner).append('.').append(f.name)
                .append(' ').append(f.desc).append('\n');
            if (op instanceof InvokeDynamicInsnNode indy) {
                for (Object arg : indy.bsmArgs) if (arg instanceof Handle h) evidence.append("  target ").append(h).append('\n');
            }
        }
        return method;
    }

    private static String constructed(MethodNode method, String descriptor) {
        var matches = ops(method, MethodInsnNode.class).filter(m -> m.getOpcode() == INVOKESPECIAL
            && m.name.equals("<init>") && m.desc.equals(descriptor)).toList();
        require(matches.size() == 1, method.name + " expected one constructor " + descriptor);
        String owner = matches.getFirst().owner;
        require(ops(method, TypeInsnNode.class).filter(op -> op.getOpcode() == NEW && op.desc.equals(owner)).count() == 1,
            method.name + " expected one NEW " + owner);
        return owner;
    }

    private static Handle function4Lambda(MethodNode method, String descriptor) {
        var sites = ops(method, InvokeDynamicInsnNode.class).toList();
        require(sites.size() == 1, method.name + " expected one lambda");
        var site = sites.getFirst();
        require(site.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && site.bsmArgs.length == 3
            && site.bsmArgs[1] instanceof Handle h && h.getTag() == H_INVOKEINTERFACE && h.getOwner().equals(F4)
            && h.getDesc().equals(descriptor), method.name + " unexpected lambda target");
        return (Handle) site.bsmArgs[1];
    }

    private static void calls(MethodNode method, String... expected) {
        var actual = ops(method, MethodInsnNode.class).map(op -> call(op.owner, op.name, op.desc)).toList();
        require(actual.equals(List.of(expected)), method.name + method.desc + " unexpected calls " + actual);
    }

    private static List<String> fields(MethodNode method, int opcode, String owner) {
        return ops(method, FieldInsnNode.class).filter(f -> f.getOpcode() == opcode && f.owner.equals(owner))
            .map(f -> f.name).toList();
    }

    private static <T> Stream<T> ops(MethodNode method, Class<T> type) {
        return Arrays.stream(method.instructions.toArray()).filter(type::isInstance).map(type::cast);
    }

    private static String desc(String result, String... parameters) {
        var out = new StringBuilder("(");
        for (String param : parameters) out.append(ref(param));
        return out.append(')').append(result.equals("V") ? "V" : ref(result)).toString();
    }

    private static String ref(String name) {
        return "L" + name + ";";
    }

    private static String call(String owner, String method, String descriptor) {
        return owner + "." + method + descriptor;
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("DFU verification failed: " + reason);
    }
}

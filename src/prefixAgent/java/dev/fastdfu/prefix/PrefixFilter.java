package dev.fastdfu.prefix;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.lang.invoke.VarHandle;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.HexFormat;
import java.util.List;
import static dev.fastdfu.prefix.TargetPatch.HANDLE;
import static dev.fastdfu.prefix.TargetPatch.VH;
import static org.objectweb.asm.Opcodes.*;

/**
 * Experimental transform for one exact named Mixin module. No premain or attach logic.
 * Both guards require the marker on the already selected live configuration class.
 * A matching resource on disk cannot activate either guard on its own.
 * Production use requires the MixinConfig definition and packages to remain unmodified
 * by foreign agents or reflective access after selection.
 */
final class PrefixFilter {
    static final String P = "org/spongepowered/asm/mixin/transformer/MixinProcessor";
    static final String C = "org/spongepowered/asm/mixin/transformer/MixinConfig";
    static final String F = "fastdfu$packages";
    static final String PROCESSOR = "4A1502B026BE4F5699A4CFA3E346EEBBA99736B98E5F5900330CD60534B4C81F";
    static final String CONFIG = "DE67D6DC7A1FDC678ED4DDA11D933A1B38A67BED1C908BDEF65BA045DD30E04B";

    private PrefixFilter() {}

    static boolean exact(byte[] data, int size, String expected) throws Exception {
        return data!=null && data.length==size && HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(data)).equals(expected);
    }

    // The selected methods are copied into the target. Their bytecode uses java.base and
    // the target's own package only. Never store configs, class names or plugin objects.
    private static boolean fastdfu$verified(VarHandle source) {
        if (source==null) return false;
        try {
            AtomicLongArray table=(AtomicLongArray)source.getVolatile();
            return table!=null && table.length()==1024;
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) { return false; }
    }

    private static long[] fastdfu$build(List<?> configs,VarHandle source) {
        try {
            // No calls to getMixinPackage on a configuration we did not transform.
            if (!fastdfu$verified(source)) return null;
            int count=configs.size();
            if (count==0) return null;
            long[] bits=new long[1032];
            bits[1024]=count;
            for (int i=0;i<count;i++) {
                String pkg=packageOf(configs.get(i));
                if (pkg==null) return null;
                if (pkg.isEmpty()) continue; // packageMatch returns false for empty prefixes
                if (!pkg.endsWith(".") || pkg.charAt(0)=='.' || pkg.contains("..") || pkg.indexOf('/')>=0)
                    return null;
                int h=pkg.hashCode();
                bits[(h>>>6)&1023] |= 1L<<(h&63);
            }
            // Keep logging out of synchronized scans. Only test processes keep a counter
            // snapshot until shutdown. The retained array contains no config or class name.
            if (Boolean.getBoolean("atmtiming.observe") || Boolean.getBoolean("fastdfucodecs.verifyPrefixes")) {
                // By this point NeoForge may already have routed System.err through
                // Log4j. Its shutdown can race these two measurements. Write the
                // pair directly to the process's stderr only for explicit audits.
                var stream=new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err),
                        true,java.nio.charset.StandardCharsets.US_ASCII);
                Runtime.getRuntime().addShutdownHook(new Thread(null,() -> {
                        stream.println(new StringBuilder("[fastdfu-prefixes] totals configs=").append(bits[1024])
                                .append(" scans=").append(bits[1025]).append(" negative=").append(bits[1026])
                                .append(" mismatches=").append(bits[1027])
                                .append("\n[fastdfu-targets] totals configs=").append(bits[1024])
                                .append(" checks=").append(bits[1028]).append(" negative=").append(bits[1029])
                                .append(" mismatches=").append(bits[1030]).append(" fallback=").append(bits[1031])
                                .toString());
                },"fastdfu-prefix-counts",0,false));
            }
            return bits;
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) { return null; }
    }

    private static boolean fastdfu$maybe(long[] bits, int count, String name) {
        if (bits==null || bits.length!=1032 || bits[1024]!=count || name==null) return true;
        int h=0;
        for (int i=0;i<name.length();i++) {
            char c=name.charAt(i);
            if (c=='/') return true;
            h=31*h+c;
            if (c=='.' && (bits[(h>>>6)&1023] & (1L<<(h&63)))!=0) return true;
        }
        return false;
    }

    // Both callers are synchronized on their processor. Counters belong to the
    // current snapshot. No class name or launch argument is retained or printed.
    private static boolean fastdfu$filter(long[] bits,VarHandle source,int count,String name) {
        if (bits==null || bits.length!=1032 || bits[1024]!=count || !fastdfu$verified(source)) return true;
        bits[1025]++;
        if (fastdfu$maybe(bits,count,name)) return true;
        bits[1026]++;
        return false;
    }

    private static void fastdfu$audit(long[] bits,VarHandle source,int count,String name,Object actual) {
        if (bits==null || bits.length!=1032 || bits[1024]!=count || !fastdfu$verified(source)) return;
        boolean negative=!fastdfu$maybe(bits,count,name);
        boolean wrong=negative && actual!=null;
        bits[1025]++;
        if(negative) bits[1026]++;
        if(wrong) bits[1027]++;
    }

    // Placeholder for a CHECKCAST and virtual getMixinPackage call in the target module.
    private static String packageOf(Object o) { throw new AssertionError(); }

    private static void importHelpers(ClassNode target,boolean verify) throws Exception {
        var source=new ClassNode();
        try (var in=PrefixFilter.class.getResourceAsStream("PrefixFilter.class")) {
            new ClassReader(in).accept(source,ClassReader.SKIP_DEBUG);
        }
        int imports=0, replacements=0, callbacks=0;
        for (var m:source.methods) {
            if (m.name.equals("lambda$fastdfu$build$0") && m.desc.equals("(Ljava/io/PrintStream;[J)V"))
                m.name="fastdfu$totals";
            if (!m.name.equals("fastdfu$build") && !m.name.equals("fastdfu$maybe")
                    && !m.name.equals("fastdfu$verified") && !m.name.equals("fastdfu$totals")
                    && !m.name.equals(verify?"fastdfu$audit":"fastdfu$filter")) continue;
            for (var op:m.instructions.toArray()) {
                if (op instanceof InvokeDynamicInsnNode indy) {
                    if (!indy.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                            || indy.bsmArgs.length!=3 || !(indy.bsmArgs[1] instanceof Handle impl)
                            || impl.getTag()!=H_INVOKESTATIC || !impl.getOwner().equals(source.name)
                            || !impl.getName().equals("lambda$fastdfu$build$0")
                            || !impl.getDesc().equals("(Ljava/io/PrintStream;[J)V"))
                        throw new IllegalStateException("unexpected lambda");
                    indy.bsmArgs[1]=new Handle(H_INVOKESTATIC,P,"fastdfu$totals",impl.getDesc(),false);
                    callbacks++;
                }
                if (!(op instanceof MethodInsnNode call)) continue;
                if (call.owner.equals(source.name) && call.name.equals("packageOf")) {
                    m.instructions.insertBefore(call,new TypeInsnNode(CHECKCAST,C));
                    m.instructions.set(call,new MethodInsnNode(INVOKEVIRTUAL,C,"getMixinPackage","()Ljava/lang/String;",false));
                    replacements++;
                } else if (call.owner.equals(source.name) &&
                        (call.name.equals("fastdfu$maybe") || call.name.equals("fastdfu$verified"))) {
                    call.owner=P;
                } else if (!call.owner.startsWith("java/")) throw new IllegalStateException("foreign helper reference");
            }
            m.access|=ACC_SYNTHETIC;
            target.methods.add(m);
            imports++;
        }
        if (imports!=5 || replacements!=1 || callbacks!=1) throw new IllegalStateException("unexpected helper layout");
    }

    private static MethodNode find(ClassNode target,String name) {
        var hits=target.methods.stream().filter(m->name.equals(m.name)).toList();
        if (hits.size()!=1) throw new IllegalStateException(name);
        return hits.getFirst();
    }

    private static AbstractInsnNode firstConfigs(MethodNode m) {
        for (var op:m.instructions) {
            if (op instanceof FieldInsnNode ref && ref.getOpcode()==GETFIELD && ref.owner.equals(P)
                    && ref.name.equals("configs") && ref.getPrevious() instanceof VarInsnNode receiver
                    && receiver.getOpcode()==ALOAD && receiver.var==0) return receiver;
        }
        throw new IllegalStateException("configs");
    }

    private static InsnList arguments() {
        var test=new InsnList();
        test.add(new VarInsnNode(ALOAD,0));
        test.add(new FieldInsnNode(GETFIELD,P,F,"[J"));
        test.add(new VarInsnNode(ALOAD,0));
        test.add(new FieldInsnNode(GETFIELD,P,HANDLE,VH));
        test.add(new VarInsnNode(ALOAD,0));
        test.add(new FieldInsnNode(GETFIELD,P,"configs","Ljava/util/List;"));
        test.add(new MethodInsnNode(INVOKEINTERFACE,"java/util/List","size","()I",true));
        test.add(new VarInsnNode(ALOAD,2));
        return test;
    }

    private static InsnList audit(int local) {
        var code=arguments();
        code.add(local<0?new InsnNode(ACONST_NULL):new VarInsnNode(ALOAD,local));
        code.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$audit","([J"+VH+"ILjava/lang/String;Ljava/lang/Object;)V",false));
        return code;
    }

    // Both old scan exits already have frames that discard the iterator. A negative
    // result takes the existing exhausted-loop branch, never an early method return.
    private static void guard(MethodNode m,boolean verify) {
        var start=firstConfigs(m);
        var op=start;
        while (!(op instanceof MethodInsnNode c && c.owner.equals("java/util/Iterator") && c.name.equals("hasNext")))
            op=op.getNext();
        var exit=(JumpInsnNode)op.getNext();
        if (exit.getOpcode()!=IFEQ) throw new IllegalStateException("scan exit");
        if(!verify) {
            var test=arguments();
            test.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$filter","([J"+VH+"ILjava/lang/String;)Z",false));
            test.add(new JumpInsnNode(IFEQ,exit.label));
            m.instructions.insertBefore(start,test);
            return;
        }
        // Verify mode inserts no bypass. Observe the original packageMatch loop's
        // chosen config (or null). Every mismatch retains the original behavior.
        AbstractInsnNode after=exit.label;
        while(after.getOpcode()<0)after=after.getNext();
        if(m.name.equals("applyMixins")) {
            if(!(after instanceof VarInsnNode v && v.getOpcode()==ALOAD && v.var==8))throw new IllegalStateException();
            m.instructions.insertBefore(after,audit(8));
        } else {
            if(!(after instanceof VarInsnNode v && v.getOpcode()==ALOAD && v.var==0))throw new IllegalStateException();
            var test=op;
            while(!(test instanceof MethodInsnNode call && call.owner.equals(C) && call.name.equals("packageMatch")))
                test=test.getNext();
            var positive=test.getNext().getNext();
            while(positive.getOpcode()<0)positive=positive.getNext();
            if(test.getNext().getOpcode()!=IFEQ || positive.getOpcode()!=ICONST_1)throw new IllegalStateException("positive branch");
            m.instructions.insertBefore(positive,audit(4));
            m.instructions.insertBefore(after,audit(-1));
        }
    }

    private static InsnList invalidate() {
        var code=new InsnList();
        code.add(new VarInsnNode(ALOAD,0));
        code.add(new InsnNode(ACONST_NULL));
        code.add(new FieldInsnNode(PUTFIELD,P,F,"[J"));
        code.add(new VarInsnNode(ALOAD,0));
        code.add(new InsnNode(ACONST_NULL));
        code.add(new FieldInsnNode(PUTFIELD,P,HANDLE,VH));
        return code;
    }

    static byte[] apply(byte[] processor, byte[] config) throws Exception {
        return apply(processor,config,false);
    }

    static byte[] apply(byte[] processor, byte[] config,boolean verify) throws Exception {
        if (!exact(processor,27367,PROCESSOR) || !exact(config,34572,CONFIG)) return null;
        var cls=new ClassNode();
        new ClassReader(processor).accept(cls,ClassReader.EXPAND_FRAMES);
        cls.fields.add(new FieldNode(ACC_PRIVATE|ACC_VOLATILE|ACC_SYNTHETIC,F,"[J",null,null));
        importHelpers(cls,verify);
        guard(find(cls,"applyMixins"),verify);
        guard(find(cls,"couldTransformClass"),verify);
        TargetPatch.processor(cls,verify);
        // Reentrant calls during plugin selection still see the old, active configs.
        // Invalidate before addAll/sort. Publish only a completely filled snapshot.
        var prep=find(cls,"prepareConfigs");
        prep.instructions.insertBefore(firstConfigs(prep),invalidate());
        var end=prep.instructions.getLast();
        while (!(end instanceof MethodInsnNode c && c.owner.equals("java/util/List") && c.name.equals("clear")))
            end=end.getPrevious();
        var build=new InsnList();
        TargetPatch.bind(build);
        build.add(new VarInsnNode(ALOAD,0));
        build.add(new VarInsnNode(ALOAD,0));
        build.add(new FieldInsnNode(GETFIELD,P,"configs","Ljava/util/List;"));
        build.add(new VarInsnNode(ALOAD,0));
        build.add(new FieldInsnNode(GETFIELD,P,HANDLE,VH));
        build.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$build","(Ljava/util/List;"+VH+")[J",false));
        build.add(new FieldInsnNode(PUTFIELD,P,F,"[J"));
        prep.instructions.insert(end,build);
        find(cls,"reload").instructions.insert(invalidate());
        var writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cls.accept(writer);
        return writer.toByteArray();
    }
}

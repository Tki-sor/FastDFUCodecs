package dev.fastdfu.opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;

/** Optional early launcher entry. No attach, agent classes in the game layer or JAR edits. */
public final class OpcodeAgent implements ClassFileTransformer {
    static final String TARGET="org/spongepowered/asm/util/Bytecode";
    private static final String MIXIN_SHA="7D09E6F007A2FFB7ED3CB4E67D044B2941B7E6521C5AE70A7527391A20EE1C0F";
    private static final String OPCODES_SHA="52774E37E2FCFD02FB7D2BB179209038DD1B5BF43CA7AE9134850E88E24AD8E6";
    private OpcodeAgent() {}

    public static void premain(String args, Instrumentation instrumentation) {
        try {
            if(Boolean.parseBoolean(System.getProperty("fastdfucodecs.enabled","true")))
                instrumentation.addTransformer(new OpcodeAgent(),false);
        } catch(RuntimeException | LinkageError unavailable) {
            skip("cannot register transformer: "+unavailable.getClass().getSimpleName());
        }
    }

    private static boolean matches(byte[] data,String expected) throws Exception {
        return data!=null && expected.equals(HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(data)));
    }

    @Override public byte[] transform(ClassLoader loader,String name,Class<?> defined,ProtectionDomain domain,byte[] raw) {
        if(!TARGET.equals(name) || defined!=null || loader==null)return null;
        try {
            if(!matches(raw,MIXIN_SHA))return skip("unrecognized Mixin code");
            // ModuleClassLoader may delegate package lookup without exposing the
            // parent class resource. Pin the class actually visible to Mixin.
            String api="org.objectweb.asm.Opcodes";
            Class<?> opcodes=Class.forName(api,false,loader);
            if(opcodes!=Class.forName(api,false,OpcodeAgent.class.getClassLoader()))
                return skip("different ASM class loaders");
            try(var in=opcodes.getResourceAsStream("Opcodes.class")){
                if(in==null || !matches(in.readNBytes(65536),OPCODES_SHA))return skip("unrecognized ASM opcodes");
            }
            // ASM is supplied by the game. Only resolve it once the exact target is known.
            byte[] changed=OpcodeTransform.apply(raw);
            System.err.println("[fastdfu-opcodes] cached opcode names for Mixin 0.16.4+0.8.7");
            return changed;
        } catch(Exception | LinkageError unavailable) {
            return skip(unavailable.getClass().getSimpleName());
        }
    }
    private static byte[] skip(String why){
        System.err.println("[fastdfu-opcodes] unchanged: "+why);
        return null;
    }
}

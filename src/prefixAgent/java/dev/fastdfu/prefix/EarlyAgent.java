package dev.fastdfu.prefix;

import dev.fastdfu.opcodes.OpcodeAgent;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;

/** No ASM references in premain or the initial class-name filter. */
public final class EarlyAgent implements ClassFileTransformer {
    private static final String ASM="52774E37E2FCFD02FB7D2BB179209038DD1B5BF43CA7AE9134850E88E24AD8E6";
    private final boolean verify;
    EarlyAgent(boolean verify){ this.verify=verify; }

    public static void premain(String args,Instrumentation it) {
        OpcodeAgent.premain(args,it); // project entry and log messages remain unmodified
        try {
            if (!Boolean.parseBoolean(System.getProperty("fastdfucodecs.enabled","true"))) {
                unchanged("disabled");
                return;
            }
            boolean audit=Boolean.getBoolean("fastdfucodecs.verifyPrefixes");
            it.addTransformer(new EarlyAgent(audit),false);
            System.err.println("[fastdfu-targets] registered mode="+(audit?"verify":"filter"));
            System.err.println("[fastdfu-prefixes] registered mode="+(audit?"verify":"filter"));
        } catch (RuntimeException | LinkageError e) {
            unchanged("registration");
        }
    }
    private static byte[] unchanged(String reason){
        System.err.println("[fastdfu-targets] unchanged reason="+reason);
        return null;
    }
    private static boolean matches(byte[] raw,String expected)throws Exception{
        return raw!=null && expected.equals(HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(raw)));
    }

    @Override public byte[] transform(Module module,ClassLoader loader,String name,Class<?> defined,
                                      ProtectionDomain domain,byte[] raw) {
        boolean writer=PrefixFilter.C.equals(name);
        if ((!writer && !PrefixFilter.P.equals(name)) || defined!=null) return null;
        if (loader==null || module==null || !"org.spongepowered.mixin".equals(module.getName())
                || module.getClassLoader()!=loader) return unchanged("module");
        try {
            byte[] config=raw;
            if (!writer) {
                // The resource is only an initial filter. The live class must also
                // expose our own exact-version marker before either guard is usable.
                if (!matches(raw,PrefixFilter.PROCESSOR)) return unchanged("processor");
                try (var in=module.getResourceAsStream(PrefixFilter.C+".class")) {
                    if (in==null) return unchanged("unreadable-config");
                    config=in.readNBytes(34573);
                }
            }
            if (!matches(config,PrefixFilter.CONFIG)) return unchanged("config");
            String api="org.objectweb.asm.Opcodes";
            Class<?> visible=Class.forName(api,false,loader);
            if (visible!=Class.forName(api,false,EarlyAgent.class.getClassLoader())) return unchanged("asm-loader");
            try (var in=visible.getResourceAsStream("Opcodes.class")){
                if (in==null || !matches(in.readNBytes(65536),ASM)) return unchanged("asm");
            }
            // First method reference into the ASM implementation. Only execute it after all pins.
            byte[] patched=writer ? TargetPatch.config(raw) : PrefixFilter.apply(raw,config,verify);
            if (patched==null) return unchanged("fingerprint");
            System.err.println("[fastdfu-targets] transformed role="+(writer?"writer":"reader")+
                    " mode="+(verify?"verify":"filter"));
            if (!writer) System.err.println("[fastdfu-prefixes] transformed mode="+(verify?"verify":"filter"));
            return patched;
        } catch (Exception | LinkageError e) { return unchanged("unavailable"); }
    }
}

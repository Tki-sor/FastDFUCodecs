package dev.fastdfu.prefix;

import java.lang.module.*;
import java.nio.file.*;
import java.util.*;

public final class CheckEarly {
    public static void main(String[] args)throws Exception {
        var path=Path.of(args[0]);
        var real=ModuleFinder.of(path).find("org.spongepowered.mixin").orElseThrow();
        var root=real.descriptor().name();
        var descriptor=ModuleDescriptor.newModule(root).packages(real.descriptor().packages()).build();
        var ref=new ModuleReference(descriptor,path.toUri()){
            public ModuleReader open()throws java.io.IOException{return real.open();}
        };
        var finder=new ModuleFinder(){
            public Optional<ModuleReference> find(String name){ return root.equals(name)?Optional.of(ref):Optional.empty(); }
            public Set<ModuleReference> findAll(){return Set.of(ref);}
        };
        var base=ModuleLayer.boot();
        var cfg=base.configuration().resolve(finder,ModuleFinder.of(),Set.of(root));
        String mode=args.length<2?"normal":args[1];
        var parent=mode.equals("other-loader")?
                new java.net.URLClassLoader(new java.net.URL[]{Path.of(args[2]).toUri().toURL()},
                        ClassLoader.getPlatformClassLoader()):ClassLoader.getSystemClassLoader();
        var ctrl=ModuleLayer.defineModulesWithOneLoader(cfg,List.of(base),parent);
        var module=ctrl.layer().findModule(root).orElseThrow();
        ctrl.addReads(module,parent.getUnnamedModule()); // ASM is on this test JVM's class path.
        var loader=module.getClassLoader();
        if(!mode.equals("normal")){
            try {
                for (String name:List.of("org/spongepowered/asm/mixin/transformer/MixinProcessor",
                        "org/spongepowered/asm/mixin/transformer/MixinConfig")) {
                    try(var raw=module.getResourceAsStream(name+".class")){
                        if(raw==null || new EarlyAgent(false).transform(module,loader,name,null,null,raw.readAllBytes())!=null)
                            throw new AssertionError("Activated with incompatible ASM");
                    }
                }
            }finally{
                if(parent instanceof java.net.URLClassLoader other)other.close();
            }
            System.out.println("jdk="+Runtime.version().feature()+" fallback="+mode+" mismatches=0");
            return;
        }
        String configName="org.spongepowered.asm.mixin.transformer.MixinConfig";
        if(Boolean.getBoolean("configFirst")) Class.forName(configName,false,loader);
        var p=Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor",false,loader);
        var c=Class.forName(configName,false,loader);
        var op=Class.forName("org.spongepowered.asm.util.Bytecode",false,loader);
        if(p.getModule()!=module||c.getModule()!=module||op.getModule()!=module)throw new AssertionError();
        var methods=Arrays.stream(p.getDeclaredMethods()).map(java.lang.reflect.Method::getName).toList();
        boolean opcode=Arrays.stream(op.getDeclaredFields()).anyMatch(f->f.getName().equals("fastdfu$opcodeNames"));
        boolean filter=methods.contains("fastdfu$filter"),audit=methods.contains("fastdfu$audit");
        boolean enable=Boolean.parseBoolean(System.getProperty("fastdfucodecs.enabled","true"));
        boolean verify=Boolean.getBoolean("fastdfucodecs.verifyPrefixes");
        boolean writer=Arrays.stream(c.getDeclaredMethods()).anyMatch(m->m.getName().equals("fastdfu$remember"));
        boolean reader=methods.contains("fastdfu$negative");
        boolean auditTargets=methods.contains("fastdfu$hit");
        if(writer!=enable || reader!=enable || auditTargets!=(enable&&verify))
            throw new AssertionError("Target guard unavailable");
        if(opcode!=enable || filter!=(enable&&!verify) || audit!=(enable&&verify))throw new AssertionError();
        System.out.println("jdk="+Runtime.version().feature()+" opcode="+opcode+" filter="+filter+" audit="+audit+
                " writer="+writer+" reader="+reader+" targetAudit="+auditTargets+" mismatches=0");
    }
}

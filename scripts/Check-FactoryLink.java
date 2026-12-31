import dev.fastdfu.transform.FactoryPatch;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import static org.objectweb.asm.Opcodes.*;

/**
 * JDK 21 or later, with FastDFU 1.21.1 NeoForge and ASM on the class path.
 * Pass ATM10's mods directory. The real registration classes are parsed, never defined.
 * Only synthetic fixtures are run. No mod initializer or game bootstrap is invoked.
 */
class CheckFactoryLink extends ClassLoader {
    static final String SAMPLE="fixture/Registrations", REG="net/neoforged/neoforge/registries/DeferredRegister";
    static final String SUP="Ljava/util/function/Supplier;", STR="Ljava/lang/String;", OBJ="Ljava/lang/Object;";
    static final String REG_DESC="("+STR+SUP+")Lnet/neoforged/neoforge/registries/DeferredHolder;";
    static final String LIST="Ljava/util/List;";
    static final int N=257;
    static final Handle META=new Handle(H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory","metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
            +"Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
            +"Ljava/lang/invoke/CallSite;",false);

    CheckFactoryLink(){super(CheckFactoryLink.class.getClassLoader());}

    static void require(boolean ok,String detail) {if (!ok) throw new AssertionError(detail);}

    static MethodNode method(ClassNode n,String name){
        var list=n.methods.stream().filter(m->m.name.equals(name)).toList();
        require(list.size()==1,n.name+" method "+name);
        return list.getFirst();
    }

    static ClassNode parse(byte[] bytes){
        var n=new ClassNode();
        new ClassReader(bytes).accept(n,0);
        return n;
    }
    static byte[] write(ClassNode n,int flags){
        var w=new ClassWriter(flags);
        n.accept(w);
        return w.toByteArray();
    }
    static AbstractInsnNode next(AbstractInsnNode op){
        do {op=op.getNext();} while (op!=null && op.getOpcode()<0);
        return op;
    }
    static void verifyEdits(ClassNode original,ClassNode changed,int count){
        write(changed,0); // also catches bytecode / constant pool overflows
        var owner=original.name;
        var factory=method(changed,"fastdfu$factory");
        var dispatch=method(changed,"fastdfu$dispatch");
        require(factory.desc.equals("(I)"+SUP) && (factory.access&ACC_STATIC)!=0,owner+" factory");
        var before=method(original,"<clinit>");
        var after=method(changed,"<clinit>");
        var changes=new TreeMap<Integer,Handle>();
        for (int k=0;k<after.instructions.size();k++){
            var ins=after.instructions.get(k);
            if (!(ins instanceof IntInsnNode push) || push.getOpcode()!=SIPUSH ||
                    !(ins.getNext() instanceof MethodInsnNode f) || !f.name.equals(factory.name))continue;
            require(f.owner.equals(owner) && f.desc.equals(factory.desc) && f.getOpcode()==INVOKESTATIC,owner+" call");
            var old=(InvokeDynamicInsnNode)before.instructions.get(k);
            require(old.bsm.equals(META) && old.desc.equals("()"+SUP) && old.name.equals("get"),owner+" bootstrap");
            var impl=(Handle)old.bsmArgs[1];
            require(impl.getOwner().equals(owner) && impl.getTag()==H_INVOKESTATIC &&
                    impl.getDesc().startsWith("()L"),owner+" implementation");
            require(next(old) instanceof MethodInsnNode reg && reg.getOpcode()==INVOKEVIRTUAL &&
                    reg.owner.startsWith(REG) && reg.name.equals("register") &&
                    reg.desc.startsWith("("+STR+SUP+")L"),owner+" register");
            require(changes.put(push.operand,impl)==null,owner+" duplicate slot");
            // Invert just the two new instructions in the test copy. The resulting class must be
            // byte-identical to an ASM round trip of the original, including every method body.
            after.instructions.remove(f);
            after.instructions.set(push,old.clone(null));
        }
        require(changes.size()==count,owner+" replacement count");
        int targets=0;
        for(var ins:dispatch.instructions) if(ins instanceof TableSwitchInsnNode sw){
            require(sw.labels.size()==count,owner+" switch");
            for(int i=0;i<sw.labels.size();i++){
                var h=changes.get(sw.min+i);
                require(h!=null && next(sw.labels.get(i)) instanceof MethodInsnNode call &&
                        call.getOpcode()==INVOKESTATIC && call.owner.equals(h.getOwner()) &&
                        call.name.equals(h.getName()) && call.desc.equals(h.getDesc()),owner+" slot "+i);
                targets++;
            }
        }
        require(targets==count,owner+" dispatch count");
        changed.methods.remove(factory);
        changed.methods.remove(dispatch);
        after.maxStack=before.maxStack;
        require(Arrays.equals(write(original,0),write(changed,0)),owner+" unrelated edits");
    }

    static void real(Path directory)throws Exception {
        Properties pins=new Properties();
        try(var f=CheckFactoryLink.class.getResourceAsStream("/fastdfucodecs/factory-targets.properties")){
            pins.load(Objects.requireNonNull(f,"missing factory targets"));
        }
        var todo=new TreeSet<>(pins.stringPropertyNames());
        int sites=0;
        try(var files=Files.list(directory)){
            for (Path p:files.filter(f->f.getFileName().toString().endsWith(".jar")).toList()){
                if(todo.isEmpty())break;
                try(var z=new ZipFile(p.toFile())){
                    for(var it=todo.iterator();it.hasNext();){
                        String key=it.next();
                        var entry=z.getEntry(key.replace('.','/')+".class");
                        if(entry==null) continue;
                        byte[] bytes;
                        try(var f=z.getInputStream(entry)){bytes=f.readAllBytes();}
                        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                        require(sha.equalsIgnoreCase(pins.getProperty(key)),key+" hash");
                        var n=parse(bytes);
                        int count;
                        try { count=FactoryPatch.apply(n); }
                        catch(IllegalStateException e) {throw new AssertionError("Failed to patch "+key,e);}
                        require(count>0,key+" skipped");
                        if(key.startsWith("cn.leolezury.eternalstarlight."))
                            dev.fastdfu.transform.CheckStarlight.verifyEdits(parse(bytes),n,count);
                        else if(dev.fastdfu.transform.CheckResourceful.target(key))
                            dev.fastdfu.transform.CheckResourceful.verifyEdits(parse(bytes),n,count);
                        else verifyEdits(parse(bytes),n,count);
                        sites+=count;
                        it.remove();
                    }
                }
            }
        }
        require(todo.isEmpty() && sites>0,"Missing targets "+todo);
        System.out.println("verified_classes="+pins.size()+" checked_slots="+sites+" unrelated_edits=0 wrong_targets=0");
    }

    static void supplier(MethodVisitor code,int i){
        code.visitInvokeDynamicInsn("get","()"+SUP,META,Type.getMethodType("()"+OBJ),
                new Handle(H_INVOKESTATIC,SAMPLE,"lambda$static$"+i,"()"+STR,false),Type.getMethodType("()"+STR));
    }
    static ClassNode fixture(){
        var n=new ClassNode();
        n.visit(V21,ACC_PUBLIC|ACC_SUPER,SAMPLE,null,"java/lang/Object",null);
        n.visitField(ACC_PUBLIC|ACC_STATIC,"calls","I",null,null);
        n.visitField(ACC_PUBLIC|ACC_STATIC,"suppliers",LIST,null,null);
        n.visitField(ACC_PUBLIC|ACC_STATIC,"untouched",SUP,null,null);
        var init=n.visitMethod(ACC_STATIC,"<clinit>","()V",null,null);
        init.visitCode();
        init.visitTypeInsn(NEW,"java/util/ArrayList");
        init.visitInsn(DUP);
        init.visitMethodInsn(INVOKESPECIAL,"java/util/ArrayList","<init>","()V",false);
        init.visitFieldInsn(PUTSTATIC,SAMPLE,"suppliers",LIST);
        for(int i=0;i<N;i++){
            var impl=n.visitMethod(ACC_STATIC|ACC_PRIVATE|ACC_SYNTHETIC,"lambda$static$"+i,"()"+STR,null,null);
            impl.visitCode();
            impl.visitFieldInsn(GETSTATIC,SAMPLE,"calls","I");
            impl.visitInsn(ICONST_1);
            impl.visitInsn(IADD);
            impl.visitFieldInsn(PUTSTATIC,SAMPLE,"calls","I");
            if(i==N-1){
                impl.visitTypeInsn(NEW,"java/lang/IllegalStateException");
                impl.visitInsn(DUP);
                impl.visitLdcInsn("fixture failure");
                impl.visitMethodInsn(INVOKESPECIAL,"java/lang/IllegalStateException","<init>","("+STR+")V",false);
                impl.visitInsn(ATHROW);
            }else{
                if(i==N-2)impl.visitInsn(ACONST_NULL);
                else impl.visitLdcInsn("value"+i);
                impl.visitInsn(ARETURN);
            }
            impl.visitMaxs(3,0);
            impl.visitEnd();
            init.visitInsn(ACONST_NULL);
            init.visitLdcInsn("name"+i);
            supplier(init,i);
            init.visitMethodInsn(INVOKEVIRTUAL,REG,"register",REG_DESC,false);
            init.visitInsn(POP);
        }
        supplier(init,0);
        init.visitFieldInsn(PUTSTATIC,SAMPLE,"untouched",SUP);
        init.visitInsn(RETURN);
        init.visitMaxs(3,0);
        init.visitEnd();
        var other=n.visitMethod(ACC_PUBLIC|ACC_STATIC,"other","()"+SUP,null,null);
        other.visitCode();
        supplier(other,1);
        other.visitInsn(ARETURN);
        other.visitMaxs(1,0);
        other.visitEnd();
        return n;
    }

    static int execute(boolean patch)throws Exception {
        var n=fixture();
        if(patch){
            int count=FactoryPatch.apply(n);
            require(count==N,"fixture count "+count);
            verifyEdits(fixture(),n,count);
            n=fixture();
            FactoryPatch.apply(n);
        }
        // Replace only the registration sink in both test copies after all patch checks.
        String sink="("+OBJ+STR+SUP+")"+OBJ;
        var save=n.visitMethod(ACC_PRIVATE|ACC_STATIC,"save",sink,null,null);
        save.visitCode();
        save.visitFieldInsn(GETSTATIC,SAMPLE,"suppliers",LIST);
        save.visitVarInsn(ALOAD,2);
        save.visitMethodInsn(INVOKEINTERFACE,"java/util/List","add","("+OBJ+")Z",true);
        save.visitInsn(POP);
        save.visitInsn(ACONST_NULL);
        save.visitInsn(ARETURN);
        save.visitMaxs(2,3);
        save.visitEnd();
        var ops=method(n,"<clinit>").instructions;
        for(var i:ops.toArray())if(i instanceof MethodInsnNode call && call.owner.equals(REG))
            ops.set(i,new MethodInsnNode(INVOKESTATIC,SAMPLE,"save",sink,false));
        var bytes=write(n,0);
        Class<?> c=new CheckFactoryLink().defineClass(null,bytes,0,bytes.length);
        var list=(List<?>)c.getField("suppliers").get(null);
        var calls=c.getField("calls");
        require(calls.getInt(null)==0 && list.size()==N,"not lazy");
        Set<Object> objects=Collections.newSetFromMap(new IdentityHashMap<>());
        objects.addAll(list);
        require(objects.size()==N,"aliased supplier");
        for(int k=0;k<2;k++)for(int i=N-1;i>=0;i--){
            var s=(Supplier<?>)list.get(i);
            if(i==N-1){
                try {s.get();throw new AssertionError("exception suppressed");}
                catch(IllegalStateException expected){require("fixture failure".equals(expected.getMessage()),"changed failure");}
            }else require(Objects.equals(i==N-2?null:"value"+i,s.get()),"wrong result "+i);
        }
        require(calls.getInt(null)==2*N,"unexpected call count");
        require(((Supplier<?>)c.getField("untouched").get(null)).get().equals("value0"),"untouched supplier");
        require(((Supplier<?>)c.getMethod("other").invoke(null)).get().equals("value1"),"other supplier");
        return (int)list.stream().map(Object::getClass).distinct().count();
    }
    public static void main(String[] args)throws Exception {
        int before=execute(false), after=execute(true);
        require(after==1,"unexpected supplier types");
        System.out.println("synthetic_slots="+N+" lazy=true distinct_objects=true repeat_checks="+(2*N)
                +" null=true exception=true unchanged_suppliers=2 classes_before="+before+" classes_after="+after);
        real(Path.of(args[0]));
    }
}

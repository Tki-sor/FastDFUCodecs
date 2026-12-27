import dev.fastdfu.transform.PathPatch;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import static org.objectweb.asm.Opcodes.*;

/**
 * Offline, JDK 21. Use the 1.21.1 NeoForge game JAR, its legacy classpath including ASM
 * and Mixin, Fast DFU, Iris and FTB Library from ATM10. No game bootstrap is performed.
 * Reads the real validator, Iris and FTB handlers. Recreates Mixin's cancellable HEAD
 * preamble and redirects the FTB flag to an isolated, mutable test field.
 */
class CheckIrisPath extends ClassLoader {
    static final String TARGET = "net/minecraft/resources/ResourceLocation";
    static final String CIR = "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    static final String IRIS = "net/irisshaders/iris/mixin/texture/MixinResourceLocation";
    static final String FTB = "dev/ftb/mods/ftblibrary/core/mixin/common/ResourceLocationMixin";
    static MethodNode read(String owner,String method) throws Exception {
        var cls = new ClassNode();
        new ClassReader(owner).accept(cls,ClassReader.SKIP_FRAMES|ClassReader.SKIP_DEBUG);
        return cls.methods.stream().filter(m->m.name.equals(method)).findFirst().orElseThrow();
    }
    static ClassNode fixture() throws Exception {
        ClassNode node = new ClassNode();
        node.visit(V21,ACC_PUBLIC,TARGET,null,"java/lang/Object",null);
        node.visitField(ACC_PUBLIC|ACC_STATIC,"lenient","Z",null,null).visitEnd();
        node.visitField(ACC_PUBLIC|ACC_STATIC,"callbacks","I",null,null).visitEnd();
        var iris=read(IRIS,"iris$allowInvalidPaths");
        iris.name="handler$fixture$"+iris.name;
        node.methods.add(iris);
        var ftb=read(FTB,"validCharFTBJ");
        int flags=0;
        for(var i:ftb.instructions) if(i instanceof FieldInsnNode f && f.getOpcode()==GETSTATIC &&
                f.name.equals("ignoreResourceLocationErrors") && f.desc.equals("Z")){
            f.owner=TARGET;
            f.name="lenient";
            flags++;
        }
        if(flags!=1)throw new AssertionError("Unexpected FTB validator");
        node.methods.add(ftb);
        var path=read(TARGET,"validPathChar");
        node.methods.add(path);
        for(var i:path.instructions.toArray()) if(i.getOpcode()==IRETURN) {
            path.instructions.insertBefore(i,new MethodInsnNode(INVOKESTATIC,TARGET,ftb.name,ftb.desc,false));
        }
        var cb=new MethodNode();
        Label resume=new Label();
        cb.visitTypeInsn(NEW,CIR);
        cb.visitInsn(DUP);
        cb.visitLdcInsn("validPathChar");
        cb.visitInsn(ICONST_1);
        cb.visitMethodInsn(INVOKESPECIAL,CIR,"<init>","(Ljava/lang/String;Z)V",false);
        cb.visitVarInsn(ASTORE,1);
        cb.visitVarInsn(ILOAD,0);
        cb.visitVarInsn(ALOAD,1);
        cb.visitMethodInsn(INVOKESTATIC,TARGET,iris.name,iris.desc,false);
        cb.visitVarInsn(ALOAD,1);
        cb.visitMethodInsn(INVOKEVIRTUAL,CIR,"isCancelled","()Z",false);
        cb.visitJumpInsn(IFEQ,resume);
        cb.visitVarInsn(ALOAD,1);
        cb.visitMethodInsn(INVOKEVIRTUAL,CIR,"getReturnValueZ","()Z",false);
        cb.visitInsn(IRETURN);
        cb.visitLabel(resume);
        path.instructions.insert(cb.instructions);
        return node;
    }
    static void reject(ClassNode n){
        try{PathPatch.apply(n);throw new AssertionError("Missing rejection");}
        catch(IllegalStateException expected){}
    }
    static Class<?> isolated(boolean patch) throws Exception {
        var node=fixture();
        if(patch){PathPatch.apply(node);reject(node);}
        // Count callbacks after verification, without modifying the measured logic.
        var counter=new MethodNode();
        counter.visitFieldInsn(GETSTATIC,TARGET,"callbacks","I");
        counter.visitInsn(ICONST_1);
        counter.visitInsn(IADD);
        counter.visitFieldInsn(PUTSTATIC,TARGET,"callbacks","I");
        node.methods.getFirst().instructions.insert(counter.instructions);
        var out=new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        node.accept(out);
        byte[] bytes=out.toByteArray();
        return new CheckIrisPath().defineClass(null,bytes,0,bytes.length);
    }
    static MethodHandle validator(Class<?> type) throws Exception {
        return MethodHandles.publicLookup().findStatic(type,"validPathChar",MethodType.methodType(boolean.class,char.class));
    }
    public static void main(String[] args) throws Throwable {
        if(!PathPatch.available())throw new AssertionError("Iris version or classpath mismatch");
        Class<?> old=isolated(false), fast=isolated(true);
        MethodHandle a=validator(old),b=validator(fast);
        for(boolean flag:new boolean[]{false,true}){
            old.getField("lenient").setBoolean(null,flag);
            fast.getField("lenient").setBoolean(null,flag);
            int accepted=0;
            for(int i=0;i<=Character.MAX_VALUE;i++){
                char ch=(char)i;
                boolean left=(boolean)a.invokeExact(ch);
                boolean right=(boolean)b.invokeExact(ch);
                if(left!=right)throw new AssertionError("Character "+i);
                if(right)accepted++;
            }
            if(accepted!=(flag?65536:66))throw new AssertionError("Accepted "+accepted);
            System.out.println("ftb_lenient="+flag+" checked=65536 accepted="+accepted+" mismatches=0");
        }
        int before=old.getField("callbacks").getInt(null),after=fast.getField("callbacks").getInt(null);
        if(before!=131072 || after!=52)throw new AssertionError("Unexpected call counts");
        var changed=fixture();
        for(var op:changed.methods.getFirst().instructions)
            if(op instanceof IntInsnNode pos && pos.operand=='Z')pos.operand='z';
        reject(changed);
        var prefix=fixture();
        prefix.methods.getLast().instructions.insert(new InsnNode(NOP));
        reject(prefix);
        var reuse=fixture();
        reuse.methods.getLast().instructions.add(new VarInsnNode(ALOAD,1));
        reject(reuse);
        System.out.println("callbacks_before="+before+" callbacks_after="+after+
            " reject_duplicate=true reject_handler_change=true reject_prefix_change=true reject_local_reuse=true");
    }
}

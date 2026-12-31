package dev.fastdfu.transform;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Group non-capturing item/block registration suppliers within a single class initializer.
 * Keep all calls to DeferredRegister, and call the original bodies only on demand.
 */
public final class FactoryPatch {
    private static final String SUPPLIER="Ljava/util/function/Supplier;";
    private static final String WRAPPER="dev/fastdfu/RegistrySupplier";
    private static final String FUNCTION="Ljava/util/function/IntFunction;";
    private static final String FACTORY="fastdfu$factory";
    private static final String DISPATCH="fastdfu$dispatch";
    private static final String ACTION="(I)Ljava/lang/Object;";
    private static final String PREFIX="net/neoforged/neoforge/registries/";
    private static final String REGISTER="(Ljava/lang/String;"+SUPPLIER+")L"+PREFIX;
    private static final Handle LAMBDA=new Handle(H_INVOKESTATIC,"java/lang/invoke/LambdaMetafactory",
            "metafactory","(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
            +"Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
            +"Ljava/lang/invoke/CallSite;",false);
    private static final Properties PINS=load();
    private FactoryPatch() {}

    private static Properties load() {
        var result=new Properties();
        try(var in=FactoryPatch.class.getResourceAsStream("/fastdfucodecs/factory-targets.properties")) {
            if(in!=null)result.load(in);
        } catch(IOException | SecurityException ex) {result.clear();}
        return result;
    }

    public static boolean available(String name) {
        return pinned(name)!=null && (!StarlightFactory.dotted(name) || StarlightFactory.ready())
                && (!ResourcefulFactory.dotted(name) || ResourcefulFactory.ready());
    }

    static byte[] pinned(String name) {
        String expected=PINS.getProperty(name);
        if(expected==null)return null;
        try(var in=FactoryPatch.class.getClassLoader().getResourceAsStream(name.replace('.','/')+".class")){
            if(in==null)return null;
            byte[] bytes=in.readNBytes(1_048_577);
            return bytes.length<=1_048_576 && expected.equalsIgnoreCase(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))) ? bytes : null;
        }catch(IOException | NoSuchAlgorithmException | SecurityException absent){return null;}
    }

    private static boolean registration(AbstractInsnNode next, boolean es, boolean rf) {
        while (next!=null && next.getOpcode()<0) next=next.getNext();
        if(es)return StarlightFactory.register(next);
        if(rf)return ResourcefulFactory.register(next);
        if(!(next instanceof MethodInsnNode m) || m.itf || m.getOpcode()!=INVOKEVIRTUAL || !m.name.equals("register"))
            return false;
        return (m.owner.equals(PREFIX+"DeferredRegister") && m.desc.equals(REGISTER+"DeferredHolder;"))
                || (m.owner.equals(PREFIX+"DeferredRegister$Blocks") && m.desc.equals(REGISTER+"DeferredBlock;"))
                || (m.owner.equals(PREFIX+"DeferredRegister$Items") && m.desc.equals(REGISTER+"DeferredItem;"));
    }

    private static Handle body(ClassNode owner,InvokeDynamicInsnNode d,Set<String> bodies, boolean es, boolean rf) {
        if(!d.name.equals("get") || !d.desc.equals("()"+SUPPLIER) || !LAMBDA.equals(d.bsm)
                || d.bsmArgs.length!=3 || !Type.getMethodType("()Ljava/lang/Object;").equals(d.bsmArgs[0])
                || !(d.bsmArgs[1] instanceof Handle h) || h.getTag()!=H_INVOKESTATIC || h.isInterface()
                || !h.getOwner().equals(owner.name) || !h.getName().startsWith("lambda$static$")
                || !h.getDesc().startsWith("()L") || !bodies.contains(h.getName()+h.getDesc())
                || !(d.bsmArgs[2] instanceof Type instantiated)
                || !instantiated.getDescriptor().equals(h.getDesc())
                || !registration(d.getNext(),es,rf))return null;
        return h;
    }

    public static int apply(ClassNode owner) {
        if(owner.version!=V21 || (owner.access&ACC_INTERFACE)!=0)throw new IllegalStateException("Unsupported registry");
        boolean es=StarlightFactory.internal(owner.name);
        boolean rf=ResourcefulFactory.internal(owner.name);
        if(es && !StarlightFactory.ready())throw new IllegalStateException("Unverified Starlight provider");
        MethodNode init=null;
        var bodies=new HashSet<String>();
        for(var m:owner.methods){
            if(m.name.equals(FACTORY)||m.name.equals(DISPATCH))throw new IllegalStateException("Registry helper exists");
            if(m.name.equals("<clinit>"))init=m;
            int mask=ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC;
            if((m.access&mask)==mask && m.name.startsWith("lambda$static$"))bodies.add(m.name+m.desc);
        }
        if(init==null || owner.methods.size()>65000)throw new IllegalStateException("Missing registry initializer");
        var sites=new LinkedHashMap<InvokeDynamicInsnNode,Handle>();
        int limit=0;
        for(var ins:init.instructions) {
            if(ins instanceof TableSwitchInsnNode || ins instanceof LookupSwitchInsnNode)
                throw new IllegalStateException("Unexpected registry switch");
            // Conservative byte budget even for widened local slots, jumps or constant references.
            if(ins.getOpcode()>=0) limit+=ins instanceof JumpInsnNode ? 8 : ins instanceof InvokeDynamicInsnNode
                    || ins instanceof IincInsnNode ? 6 : ins instanceof MethodInsnNode ? 5 : 4;
            if(ins instanceof InvokeDynamicInsnNode d) {
                var h=body(owner,d,bodies,es,rf);
                if(h!=null) sites.put(d,h);
            }
        }
        if(limit>65000 || sites.size()<100 || sites.size()>2048)
            throw new IllegalStateException("Unsupported registry size or factory signature");
        // The early Handcrafted creative tab runs before its children exist. Keep its original indy.
        if(rf)ResourcefulFactory.guard(owner,init,sites);
        var make=new MethodNode(ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC,FACTORY,"(I)"+SUPPLIER,null,null);
        make.visitCode();
        make.visitTypeInsn(NEW,WRAPPER);
        make.visitInsn(DUP);
        var sig=Type.getMethodType(ACTION);
        make.visitInvokeDynamicInsn("apply","()"+FUNCTION,LAMBDA,sig,
                new Handle(H_INVOKESTATIC,owner.name,DISPATCH,ACTION,false),sig);
        make.visitVarInsn(ILOAD,0);
        make.visitMethodInsn(INVOKESPECIAL,WRAPPER,"<init>","("+FUNCTION+"I)V",false);
        make.visitInsn(ARETURN);
        make.visitMaxs(4,1);
        make.visitEnd();

        var dispatch=new MethodNode(ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC,DISPATCH,ACTION,null,null);
        var labels=new Label[sites.size()];
        Arrays.setAll(labels,i->new Label());
        var invalid=new Label();
        dispatch.visitCode();
        dispatch.visitVarInsn(ILOAD,0);
        dispatch.visitTableSwitchInsn(0,labels.length-1,invalid,labels);
        int index=0;
        for(var site:sites.entrySet()){
            var h=site.getValue();
            dispatch.visitLabel(labels[index++]);
            dispatch.visitFrame(F_SAME,0,null,0,null);
            dispatch.visitMethodInsn(INVOKESTATIC,h.getOwner(),h.getName(),h.getDesc(),false);
            dispatch.visitInsn(ARETURN);
        }
        dispatch.visitLabel(invalid);
        dispatch.visitFrame(F_SAME,0,null,0,null);
        dispatch.visitTypeInsn(NEW,"java/lang/AssertionError");
        dispatch.visitInsn(DUP);
        dispatch.visitMethodInsn(INVOKESPECIAL,"java/lang/AssertionError","<init>","()V",false);
        dispatch.visitInsn(ATHROW);
        dispatch.visitMaxs(2,1);
        dispatch.visitEnd();

        if(es)StarlightFactory.guard(owner,init,sites);
        index=0;
        for(var d:sites.keySet()){
            if(es || rf)StarlightFactory.resolve(init,d);
            init.instructions.insertBefore(d,new IntInsnNode(SIPUSH,index++));
            init.instructions.set(d,new MethodInsnNode(INVOKESTATIC,owner.name,FACTORY,"(I)"+SUPPLIER,false));
        }
        owner.methods.add(make);
        owner.methods.add(dispatch);
        return sites.size();
    }
}

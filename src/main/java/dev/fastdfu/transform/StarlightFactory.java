package dev.fastdfu.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Checks the provider and complete registration sequence for Eternal Starlight 0.9.1 on NeoForge. */
final class StarlightFactory {
    private static final String BASE="cn/leolezury/eternalstarlight/";
    private static final String ITEMS=BASE+"common/registry/ESItems", BLOCKS=BASE+"common/registry/ESBlocks";
    private static final String REGISTER=BASE+"common/platform/registry/RegistrationProvider";
    private static final String PLATFORM=BASE+"common/platform/ESPlatform";
    private static final String NEO=BASE+"neoforge/platform/ESNeoPlatform";
    private static final String PROVIDER=NEO+"$NeoForgeRegistrationProvider";
    private static final String RESULT="L"+BASE+"common/platform/registry/RegistryObject;";
    private static final String REG="L"+REGISTER+";";
    private static final String RESOURCE="Lnet/minecraft/resources/ResourceKey;";
    private static final String STRING="Ljava/lang/String;";
    private static final String REG_DESC="("+STRING+"Ljava/util/function/Supplier;)"+RESULT;
    private static final String SERVICE="("+RESOURCE+STRING+")"+REG;
    private static final String CLASS="java/lang/Class";
    private StarlightFactory() {}

    static boolean internal(String s){return ITEMS.equals(s)||BLOCKS.equals(s);}
    static boolean dotted(String s){return internal(s.replace('.','/'));}
    static boolean conflicts(String name){
        String s=name.replace('.','/');
        return REGISTER.equals(s)||PLATFORM.equals(s)||NEO.equals(s)||PROVIDER.equals(s)
                ||(PROVIDER+"$1").equals(s)||"net/neoforged/neoforge/registries/DeferredRegister".equals(s);
    }
    private static final class Pins {
        static final boolean ok =
            RadioPatch.verified(REGISTER,"03D512588412928ABD92583E870FD746CA8A7C4B17574216EEB1435573941A6B")!=null
            && RadioPatch.verified(PLATFORM,"902E963E6EADF321C0E9DB3BEEFC5383993FBC25351623BF8EC2F9E132B6358F")!=null
            && RadioPatch.verified(NEO,"1CF7D1949D36EF9DC967CA2F81F07BCE64F787AE9AC3018343ED24A74E32B5AF")!=null
            && RadioPatch.verified(PROVIDER,"B600DEFC3A7EFCDFD969D7EA5B98ABDC7FE5173B558904F2AEF0949425927D75")!=null
            && RadioPatch.verified(PROVIDER+"$1","543DEACBB9731472B67827DA8097219D1158BFF61196DB334C0FD63A91FBE557")!=null;
    }
    static boolean ready(){return Pins.ok;}
    static boolean register(AbstractInsnNode i){
        return i instanceof MethodInsnNode m && m.getOpcode()==INVOKEINTERFACE && m.itf
                && REGISTER.equals(m.owner) && m.name.equals("register") && REG_DESC.equals(m.desc);
    }
    private static void require(boolean ok){
        if(!ok)throw new IllegalStateException("Unknown Eternal Starlight registration layout");
    }
    private static boolean field(AbstractInsnNode op,int code,String owner,String name,String desc){
        return op instanceof FieldInsnNode f && f.getOpcode()==code && owner.equals(f.owner)
                && name.equals(f.name) && desc.equals(f.desc);
    }
    private static void receiverClass(InsnList guard){
        guard.add(new InsnNode(DUP));
        guard.add(new MethodInsnNode(INVOKEVIRTUAL,"java/lang/Object","getClass","()Ljava/lang/Class;",false));
    }
    private static void module(InsnList guard){
        guard.add(new MethodInsnNode(INVOKEVIRTUAL,CLASS,"getModule","()Ljava/lang/Module;",false));
    }
    static void guard(ClassNode owner, MethodNode init, LinkedHashMap<InvokeDynamicInsnNode,Handle> sites){
        boolean items=ITEMS.equals(owner.name);
        int count=items?1027:790;
        String type=items?"ITEM":"BLOCK", provider=type+"S";
        // The plugin gates the owner's resource SHA-256 and the five wrapper pins before apply().
        require(internal(owner.name) && init.access==ACC_STATIC && init.desc.equals("()V")
                && init.maxStack>=3 && init.maxLocals==0 && init.tryCatchBlocks.isEmpty()
                && sites.size()==count && owner.fields.size()==count+1);
        var fields=new HashSet<String>();
        for(var f:owner.fields){
            require(f.access==(ACC_PUBLIC|ACC_STATIC|ACC_FINAL) && fields.add(f.name)
                    && (provider.equals(f.name)?REG:RESULT).equals(f.desc));
        }
        require(fields.remove(provider));
        var ops=new ArrayList<AbstractInsnNode>();
        for(var i:init.instructions){
            require(!(i instanceof FrameNode));
            if(i.getOpcode()>=0)ops.add(i);
        }
        require(ops.size()==5*count+5 && ops.getLast().getOpcode()==RETURN
                && field(ops.get(0),GETSTATIC,"net/minecraft/core/registries/Registries",type,RESOURCE)
                && ops.get(1) instanceof LdcInsnNode ns && "eternal_starlight".equals(ns.cst)
                && ops.get(2) instanceof MethodInsnNode get && get.itf && get.getOpcode()==INVOKESTATIC
                && REGISTER.equals(get.owner) && get.name.equals("get") && SERVICE.equals(get.desc)
                && field(ops.get(3),PUTSTATIC,owner.name,provider,REG));
        var handles=new HashSet<Handle>();
        var ids=new HashSet<String>();
        for(int k=0;k<count;k++){
            int i=4+5*k;
            require(field(ops.get(i),GETSTATIC,owner.name,provider,REG)
                    && ops.get(i+1) instanceof LdcInsnNode key && key.cst instanceof String id && ids.add(id)
                    && ops.get(i+2) instanceof InvokeDynamicInsnNode site && sites.containsKey(site)
                    && handles.add(sites.get(site)) && register(ops.get(i+3))
                    && ops.get(i+4) instanceof FieldInsnNode store && fields.remove(store.name)
                    && field(store,PUTSTATIC,owner.name,store.name,RESULT));
        }
        require(fields.isEmpty());

        // After the first GETSTATIC the actual receiver remains on the operand stack.
        // No second lookup, no attempt to access the package-private class via ldc.
        var fallback=new LabelNode();
        var check=new InsnList();
        check.add(new InsnNode(DUP));
        check.add(new JumpInsnNode(IFNULL,fallback));
        receiverClass(check);
        check.add(new MethodInsnNode(INVOKEVIRTUAL,CLASS,"getName","()Ljava/lang/String;",false));
        check.add(new LdcInsnNode(PROVIDER.replace('/','.')));
        check.add(new MethodInsnNode(INVOKEVIRTUAL,"java/lang/String","equals","(Ljava/lang/Object;)Z",false));
        check.add(new JumpInsnNode(IFEQ,fallback));
        receiverClass(check);
        module(check);
        check.add(new LdcInsnNode(Type.getObjectType(owner.name)));
        module(check);
        check.add(new JumpInsnNode(IF_ACMPNE,fallback));

        // Keep final field writes inside <clinit>. Unknown platform implementations see
        // every original indy at the original position relative to registration calls.
        var cold=new InsnList();
        cold.add(fallback);
        cold.add(new FrameNode(F_SAME1,0,null,1,new Object[]{REGISTER}));
        for(int i=5;i<ops.size();i++)cold.add(ops.get(i).clone(null));
        init.instructions.insert(ops.get(4),check);
        init.instructions.add(cold);
    }

    static void resolve(MethodNode init, InvokeDynamicInsnNode site){
        // Link the implementation handle and instantiated return descriptor at the site.
        // Resolution does not invoke the supplier. ESBlocks uses 176 different return types.
        for(int i=1;i<=2;i++){
            init.instructions.insertBefore(site,new LdcInsnNode(site.bsmArgs[i]));
            init.instructions.insertBefore(site,new InsnNode(POP));
        }
    }
}

package dev.fastdfu.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** A single plugin instance owns these observations. Both game classes must
 * pass their checks in postApply before Curios is considered even on another thread.
 * The observations never initialize, change or retain either game class. */
public final class SlotTagPatch {
    private static final String CURIOS="top/theillusivec4/curios/mixin/CuriosImplMixinHooks";
    private static final String TAG="net/minecraft/tags/TagKey";
    private static final String ITEMS="net/minecraft/tags/ItemTags";
    private static final String RL="net/minecraft/resources/ResourceLocation";
    private static final String CACHE="dev/fastdfu/SlotTags";
    private static final String HELPER="fastdfu$slotKey";
    private static final String MAKE="(L"+RL+";)L"+TAG+";";
    private static final String FIND="(L"+RL+";Ljava/lang/String;)L"+TAG+";";
    private static final String TEST="lambda$static$8";
    private static final String SIG="(Ltop/theillusivec4/curios/api/SlotResult;)Z";
    private static final String CODEC="(Lnet/minecraft/resources/ResourceKey;)Lcom/mojang/serialization/Codec;";
    private static final String VALID="(Ltop/theillusivec4/curios/api/SlotContext;Lnet/minecraft/world/item/ItemStack;)Z";
    private static final String TAG_RETURN="(Lcom/mojang/serialization/Codec;Lnet/minecraft/resources/ResourceKey;)Lcom/mojang/serialization/Codec;";
    private static final String VALID_HEAD="(Ltop/theillusivec4/curios/api/SlotContext;Lnet/minecraft/world/item/ItemStack;"
            +"Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V";

    private static final class Pinned {
        static final byte[] hooks=RadioPatch.verified(CURIOS,"0d3af7a769fbe99e5cea12429b19044f9731a69c27f6f17d04c758ccb243daa0");
        static final byte[] items=hooks==null ? null : RadioPatch.verified(ITEMS,"3E5A7D02E49AAF9A2BD710706800481385DC2DA7C1F33C48E26C887D2007E3D8");
        static final byte[] key=items==null ? null : pinKey();
        private static byte[] pinKey(){
            var file=RadioPatch.verified(TAG,"89894D0C199D668C17D9236783541578E2FDD9074D34F242BD0CDC78EA89875B");
            return file!=null ? file : RadioPatch.verified(TAG,"5E2ED0A837215D118C3AF221E20093A02E74C60C50ED8EB8B01CF1AC66763813");
        }
    }

    public static boolean available(){return Pinned.key!=null;}
    static boolean anchor(String key){
        return key.equals("SlotTagsAnchor") || key.equals("SlotTagKeyAnchor") || key.equals("SlotItemTagsAnchor");
    }
    static boolean supports(String key,String target){
        if(!anchor(key))return false;
        String expected=switch(key){
            case "SlotTagsAnchor" -> CURIOS;
            case "SlotTagKeyAnchor" -> TAG;
            default -> ITEMS;
        };
        return expected.replace('/','.').equals(target) && available();
    }
    private static void require(boolean ok){
        if(!ok)throw new IllegalStateException("Unsupported slot tag bytecode or load order");
    }

    private int state;
    private synchronized void observed(int bit,boolean verified){
        state=verified && (state&bit)==0 ? state|bit : -1;
    }
    private synchronized void reserve(){
        int prior=state;
        state=-1; // Duplicate or premature Curios inspection can never enable a later retry.
        require(prior==3);
    }
    public void tagKey(ClassNode node){observe(node,TAG,Pinned.key,1);}
    public void itemTags(ClassNode node){observe(node,ITEMS,Pinned.items,2);}
    private void observe(ClassNode node,String owner,byte[] pin,int bit){
        boolean ok=false;
        try{check(node,owner,pin); ok=true;}
        finally{observed(bit,ok);}
    }

    // None of these three methods is called by the cached operations. Do not
    // change their ABI or code, e.g. CodecUI's return handlers and Iron's HEAD injection.
    private static boolean unrelated(String owner,MethodNode m){
        return TAG.equals(owner) && CODEC.equals(m.desc) && ("codec".equals(m.name)||"hashedCodec".equals(m.name))
            || CURIOS.equals(owner) && VALID.equals(m.desc) && "isStackValid".equals(m.name);
    }
    private static void check(ClassNode node,String owner,byte[] raw){
        require(raw!=null && owner.equals(node.name) && node.version==V21);
        var base=new ClassNode();
        new ClassReader(raw).accept(base,ClassReader.SKIP_FRAMES|ClassReader.SKIP_DEBUG);
        require(base.access==node.access && base.superName.equals(node.superName) && base.interfaces.equals(node.interfaces)
                && base.fields.size()==node.fields.size());
        for(int i=0;i<base.fields.size();i++){
            FieldNode f=base.fields.get(i), g=node.fields.get(i);
            require(f.access==g.access && f.name.equals(g.name) && f.desc.equals(g.desc) && Objects.equals(f.value,g.value));
        }
        var live=new LinkedHashMap<String,MethodNode>();
        for(var m:node.methods){
            require(!HELPER.equals(m.name) && live.put(m.name+m.desc,m)==null);
        }
        var selected=new ClassNode();
        var unchanged=new ClassNode();
        for(var m:base.methods){
            var actual=live.remove(m.name+m.desc);
            require(actual!=null && m.access==actual.access);
            if(unrelated(owner,m))continue;
            selected.methods.add(actual);
            unchanged.methods.add(m);
        }
        // New handlers must be private, static and reached from one of the
        // unrelated methods. Never allow a new field writer or an overload
        // of an operation participating in tag lookup.
        var referenced=new HashSet<String>();
        for(var extra:live.values()){
            require(!ITEMS.equals(owner) && (extra.access & ~ACC_SYNTHETIC)==(ACC_PRIVATE|ACC_STATIC));
            require((TAG.equals(owner)?TAG_RETURN:VALID_HEAD).equals(extra.desc));
            require(base.methods.stream().noneMatch(orig->orig.name.equals(extra.name)));
        }
        for(var m:node.methods)if(unrelated(owner,m) || live.containsKey(m.name+m.desc)){
            for(var op:m.instructions){
                if(op instanceof FieldInsnNode f && owner.equals(f.owner))
                    require(f.getOpcode()!=PUTFIELD && f.getOpcode()!=PUTSTATIC);
                if(unrelated(owner,m) && op instanceof MethodInsnNode call && owner.equals(call.owner)
                        && call.getOpcode()==INVOKESTATIC && live.containsKey(call.name+call.desc))
                    referenced.add(call.name+call.desc);
            }
        }
        require(referenced.equals(live.keySet()));
        require(Arrays.equals(RadioPatch.methods(unchanged),RadioPatch.methods(selected)));
    }

    public void apply(ClassNode target){
        reserve();
        check(target,CURIOS,Pinned.hooks);
        var methods=target.methods.stream().filter(m->m.name.equals(TEST)).toList();
        require(methods.size()==1 && methods.getFirst().desc.equals(SIG));
        var test=methods.getFirst();
        var ops=Arrays.stream(test.instructions.toArray()).filter(i->i.getOpcode()>=0).toList();
        var calls=new ArrayList<MethodInsnNode>();
        var paths=new ArrayList<AbstractInsnNode>();
        for(int i=3;i<ops.size();i++){
            if(!(ops.get(i) instanceof MethodInsnNode call) || !ITEMS.equals(call.owner) ||
                    !"create".equals(call.name) || !MAKE.equals(call.desc))continue;
            require(call.getOpcode()==INVOKESTATIC && !call.itf);
            require(ops.get(i-1) instanceof MethodInsnNode factory && RL.equals(factory.owner)
                    && factory.name.equals("fromNamespaceAndPath") && factory.getOpcode()==INVOKESTATIC);
            require(ops.get(i-3) instanceof LdcInsnNode ns && "curios".equals(ns.cst));
            var path=ops.get(i-2);
            require(path instanceof VarInsnNode v && v.getOpcode()==ALOAD && v.var==1 ||
                    path instanceof LdcInsnNode k && "curio".equals(k.cst));
            calls.add(call);
            paths.add(path.clone(Map.of()));
        }
        require(calls.size()==2);
        // All checks precede any mutation. ALOAD/LDC reuses the raw path;
        // the location factory, including all modded validation, still runs first.
        var helper=helper();
        for(int i=0;i<2;i++){
            var call=calls.get(i);
            test.instructions.insertBefore(call,paths.get(i));
            test.instructions.set(call,new MethodInsnNode(INVOKESTATIC,CURIOS,HELPER,FIND,false));
        }
        test.maxStack=Math.max(test.maxStack,2);
        target.methods.add(helper);
    }

    private static MethodNode helper(){
        var m=new MethodNode(ACC_STATIC|ACC_PRIVATE|ACC_SYNTHETIC,HELPER,FIND,null,null);
        var miss=new Label();
        var hit=new Label();
        var locals=new Object[]{RL,"java/lang/String",TAG};
        m.visitCode();
        m.visitVarInsn(ALOAD,1);
        m.visitLdcInsn(Type.getObjectType(TAG));
        m.visitMethodInsn(INVOKESTATIC,CACHE,"find","(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;",false);
        m.visitTypeInsn(CHECKCAST,TAG);
        m.visitVarInsn(ASTORE,2);
        m.visitVarInsn(ALOAD,2);
        m.visitJumpInsn(IFNULL,miss);
        // A mod can remap the same raw path to different locations. Validate
        // the constructed location against the cached key before every hit.
        m.visitVarInsn(ALOAD,0);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKEVIRTUAL,TAG,"location","()L"+RL+";",false);
        m.visitMethodInsn(INVOKESTATIC,"java/util/Objects","equals","(Ljava/lang/Object;Ljava/lang/Object;)Z",false);
        m.visitJumpInsn(IFEQ,miss);
        m.visitFieldInsn(GETSTATIC,"dev/fastdfu/Options","VERIFY_SLOT_TAGS","Z");
        m.visitJumpInsn(IFEQ,hit);
        m.visitVarInsn(ALOAD,2);
        m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKESTATIC,ITEMS,"create",MAKE,false);
        m.visitMethodInsn(INVOKESTATIC,CACHE,"verify","(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",false);
        m.visitTypeInsn(CHECKCAST,TAG);
        m.visitInsn(ARETURN);
        m.visitLabel(hit);
        m.visitFrame(F_NEW,3,locals,0,null);
        m.visitFieldInsn(GETSTATIC,"dev/fastdfu/Stats","SLOT_HIT","Ldev/fastdfu/Stats;");
        m.visitMethodInsn(INVOKEVIRTUAL,"dev/fastdfu/Stats","hit","()V",false);
        m.visitVarInsn(ALOAD,2);
        m.visitInsn(ARETURN);
        m.visitLabel(miss);
        m.visitFrame(F_NEW,3,locals,0,null);
        m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKESTATIC,ITEMS,"create",MAKE,false);
        m.visitVarInsn(ASTORE,2);
        m.visitVarInsn(ALOAD,1);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKESTATIC,CACHE,"remember","(Ljava/lang/String;Ljava/lang/Object;)V",false);
        m.visitVarInsn(ALOAD,2);
        m.visitInsn(ARETURN);
        m.visitMaxs(2,3);
        m.visitEnd();
        return m;
    }
}

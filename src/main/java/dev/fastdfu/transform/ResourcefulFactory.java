package dev.fastdfu.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Four specific Resourceful Lib callers on NeoForge 21.1.259. Verify before touching the live tree. */
final class ResourcefulFactory {
    private static final String AD="earth/terrarium/adastra/common/registry/Mod";
    private static final String HC="earth/terrarium/handcrafted/common/registry/Mod";
    private static final String BASE="com/teamresourceful/resourcefullib/common/registry/";
    private static final String API=BASE+"ResourcefulRegistry", FACADE=BASE+"ResourcefulRegistries";
    private static final String REG="L"+API+";", ENTRY="L"+BASE+"RegistryEntry;";
    private static final String STRING="Ljava/lang/String;", MC_REG="Lnet/minecraft/core/Registry;";
    private static final String REGISTER="("+STRING+"Ljava/util/function/Supplier;)"+ENTRY;
    private static final String CLASS="Ljava/lang/Class;";
    private static final String GUARD="("+CLASS+CLASS+CLASS+"[Ljava/lang/Object;[I)Z";
    private static final String DEFERRED="net/neoforged/neoforge/registries/DeferredRegister";
    private static final Map<String,String> CHAIN=Map.of(
        API,"AA7E840A3DBC6A9AE336D438E9A9BF214AB8451E3A0F74C58AC471241906FCDE",
        FACADE,"C2AA22782B084E11ECF2847FD1CEE27EF2605FA013E3E72DEB201D3176286357",
        BASE+"ResourcefulRegistryChild","EC6E0AAEEE95800D4CAB0A2F5CACA18682F74AB3361DDDC674CC0A51D680ABDF",
        BASE+"RegistryEntry","1E9ADC07ED8C948DBF9DD21D886BEE876BD81DCE16033D49C0E580296ADA5065",
        BASE+"RegistryEntries","2F9BFEC3DF1F4C9276D58E0BFAB542E1FF211D6DD8B70DA5E77872C22E56C4F8",
        BASE+"neoforge/ResourcefulRegistriesImpl","37EB36D027055892B4FAC5CD72539F60E19D1BF0392799457323D675A9E5030F",
        BASE+"neoforge/NeoForgeResourcefulRegistry","3B2FB2682278AFF0B20D4DB4CD22DFEFB50C4752961204B5D49CAE8B0D203500",
        BASE+"neoforge/NeoForgeRegistryEntry","F9B2E1F447951ACF15DB6D109973652145334CFB85C03A11E219650B3E3A8023",
        DEFERRED,"CD5DA7B9AD502D54A3265CDE9C64F2CED86986ECCE6C301A153821761C4ECB95");
    private ResourcefulFactory() {}

    static boolean internal(String s){
        return (AD+"Items").equals(s)||(AD+"Blocks").equals(s)||(HC+"Items").equals(s)||(HC+"Blocks").equals(s);
    }
    static boolean dotted(String s){return internal(s.replace('.','/'));}
    static boolean conflicts(String s){return CHAIN.containsKey(s.replace('.','/'));}
    private static final class Pins {
        static final boolean ok=verify();
        private static boolean verify(){
            for(var p:CHAIN.entrySet())if(RadioPatch.verified(p.getKey(),p.getValue())==null)return false;
            return true;
        }
    }
    static boolean ready(){return dev.fastdfu.Options.RESOURCEFUL_FACTORIES && Pins.ok;}
    static boolean register(AbstractInsnNode i){
        return i instanceof MethodInsnNode m && m.itf && m.getOpcode()==INVOKEINTERFACE && API.equals(m.owner)
                && "register".equals(m.name) && REGISTER.equals(m.desc);
    }
    private static void require(boolean ok){
        if(!ok)throw new IllegalStateException("Unknown Resourceful Lib registration layout");
    }
    private static boolean field(AbstractInsnNode i,int op,String owner,String name,String desc){
        return i instanceof FieldInsnNode f && f.getOpcode()==op && owner.equals(f.owner)
                && name.equals(f.name) && desc.equals(f.desc);
    }
    private static boolean create(AbstractInsnNode i,String inputs){
        return i instanceof MethodInsnNode m && m.getOpcode()==INVOKESTATIC && !m.itf
                && FACADE.equals(m.owner) && "create".equals(m.name) && ("("+inputs+")"+REG).equals(m.desc);
    }

    // A count or a set of keys would also admit permutations of supplier bodies, parents or result fields.
    // Compare all method instructions, including bootstrap arguments, and the entire declared field layout.
    private static void original(ClassNode live){
        require(ready() && internal(live.name));
        byte[] bytes=FactoryPatch.pinned(live.name.replace('/','.'));
        require(bytes!=null);
        var src=new ClassNode();
        new ClassReader(bytes).accept(src,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        require(src.name.equals(live.name) && src.version==live.version && src.access==live.access
                && src.superName.equals(live.superName) && src.interfaces.equals(live.interfaces)
                && src.fields.size()==live.fields.size() && src.methods.size()==live.methods.size()
                && Arrays.equals(RadioPatch.methods(src),RadioPatch.methods(live)));
        for(int k=0;k<src.fields.size();k++){
            var a=src.fields.get(k);var b=live.fields.get(k);
            require(a.access==b.access && b.access==(ACC_PUBLIC|ACC_STATIC|ACC_FINAL)
                    && a.name.equals(b.name) && a.desc.equals(b.desc) && b.value==null);
        }
    }

    static void guard(ClassNode c,MethodNode init,LinkedHashMap<InvokeDynamicInsnNode,Handle> sites){
        original(c);
        boolean ad=c.name.startsWith(AD), items=c.name.endsWith("Items"), tab=items&&!ad;
        int roots=tab?2:1, size=ad?(items?10:21):(items?29:30);
        int n=ad?(items?398:328):(items?285:267);
        require(init.access==ACC_STATIC && "()V".equals(init.desc) && init.maxLocals==0 && init.maxStack>=3
                && init.tryCatchBlocks.isEmpty() && sites.size()==n+(tab?1:0));
        var ops=new ArrayList<AbstractInsnNode>();
        for(var i:init.instructions){
            require(!(i instanceof FrameNode));
            if(i.getOpcode()>=0)ops.add(i);
        }
        var providers=new ArrayList<String>();
        var parents=new int[size];
        int pos=0;
        for(int k=0;k<roots;k++){
            String key=k==1?"CREATIVE_MODE_TAB":items?"ITEM":"BLOCK";
            String name=k==1?"TABS":key+"S";
            require(field(ops.get(pos++),GETSTATIC,"net/minecraft/core/registries/BuiltInRegistries",key,
                          k==1?MC_REG:"Lnet/minecraft/core/DefaultedRegistry;")
                    && ops.get(pos++) instanceof LdcInsnNode id && (ad?"ad_astra":"handcrafted").equals(id.cst)
                    && create(ops.get(pos++),MC_REG+STRING)
                    && field(ops.get(pos++),PUTSTATIC,c.name,name,REG));
            providers.add(name);
            parents[k]=-1;
        }
        if(tab){
            // Preserve this earlier registration, even on the accepted path. Its children do not exist yet.
            require(field(ops.get(pos),GETSTATIC,c.name,"TABS",REG)
                    && ops.get(pos+2) instanceof InvokeDynamicInsnNode d && sites.remove(d)!=null
                    && register(ops.get(pos+3)));
            pos+=5;
        }
        for(int k=roots;k<size;k++){
            require(ops.get(pos) instanceof FieldInsnNode && ops.get(pos+2) instanceof FieldInsnNode);
            var from=(FieldInsnNode)ops.get(pos);var to=(FieldInsnNode)ops.get(pos+2);
            parents[k]=providers.indexOf(from.name);
            require(parents[k]>=0 && !providers.contains(to.name) && field(from,GETSTATIC,c.name,from.name,REG)
                    && create(ops.get(pos+1),REG) && field(to,PUTSTATIC,c.name,to.name,REG));
            providers.add(to.name);
            pos+=3;
        }
        int start=pos;
        var handles=new HashSet<Handle>();
        var ids=new HashSet<String>();
        var fields=new HashSet<String>();
        for(int k=0;k<n;k++,pos+=5){
            require(ops.get(pos) instanceof FieldInsnNode f && providers.contains(f.name)
                    && field(f,GETSTATIC,c.name,f.name,REG) && ops.get(pos+1) instanceof LdcInsnNode key
                    && key.cst instanceof String id && ids.add(id) && ops.get(pos+2) instanceof InvokeDynamicInsnNode d
                    && sites.containsKey(d) && handles.add(sites.get(d)) && register(ops.get(pos+3))
                    && ops.get(pos+4) instanceof FieldInsnNode store && fields.add(store.name)
                    && field(store,PUTSTATIC,c.name,store.name,ENTRY));
        }
        require(sites.size()==n && ops.size()==pos+1+(ad&&items?12*11:0) && ops.getLast().getOpcode()==RETURN);

        // No changes to the original tree before this point. All registry fields are assigned once and final.
        // Check the actual objects after creation and before any replaced site. Use no extra locals.
        var guard=new InsnList();
        for(String name:new String[]{c.name,API,FACADE})guard.add(new LdcInsnNode(Type.getObjectType(name)));
        guard.add(new IntInsnNode(BIPUSH,size));
        guard.add(new TypeInsnNode(ANEWARRAY,"java/lang/Object"));
        for(int i=0;i<size;i++){
            guard.add(new InsnNode(DUP));
            guard.add(new IntInsnNode(BIPUSH,i));
            guard.add(new FieldInsnNode(GETSTATIC,c.name,providers.get(i),REG));
            guard.add(new InsnNode(AASTORE));
        }
        guard.add(new IntInsnNode(BIPUSH,size));
        guard.add(new IntInsnNode(NEWARRAY,T_INT));
        for(int i=0;i<size;i++){
            guard.add(new InsnNode(DUP));
            guard.add(new IntInsnNode(BIPUSH,i));
            guard.add(new IntInsnNode(BIPUSH,parents[i]));
            guard.add(new InsnNode(IASTORE));
        }
        guard.add(new MethodInsnNode(INVOKESTATIC,"dev/fastdfu/ResourcefulGuard","matches",GUARD,false));
        var cold=new LabelNode();var join=new LabelNode();
        guard.add(new JumpInsnNode(IFEQ,cold));

        // Both arms start and finish at an empty stack. The original indy remains on the cold arm only.
        // Share the 12 non-indy Ad Astra spawn eggs and the return, with their original instruction order.
        var tail=new InsnList();
        tail.add(new JumpInsnNode(GOTO,join));
        tail.add(cold);
        tail.add(new FrameNode(F_SAME,0,null,0,null));
        for(int i=start;i<pos;i++)tail.add(ops.get(i).clone(null));
        tail.add(join);
        tail.add(new FrameNode(F_SAME,0,null,0,null));
        init.instructions.insertBefore(ops.get(start),guard);
        init.instructions.insert(ops.get(pos-1),tail);
        init.maxStack=Math.max(init.maxStack,8);
    }
}

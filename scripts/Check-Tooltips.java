import dev.fastdfu.*;
import dev.fastdfu.transform.TooltipPatch;
import dev.fastdfu.transform.SlotTagPatch;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Execute pinned handlers against fixtures, without loading the whole pack. JDK 21 + ASM commons/tree. */
class CheckTooltips extends ClassLoader {
    static final String CURIOS="top/theillusivec4/curios/mixin/CuriosImplMixinHooks";
    static final String ASTRAL="hellfirepvp/astralsorcery/common/event/handler/TooltipEventHandler";
    public record SlotContext(String identifier) {}
    public record SlotResult(SlotContext slotContext,ItemStack stack) {}
    public record Location(String value) {
        static int creations;
        static String suffix="";
        static boolean throwNow;
        public static Location fromNamespaceAndPath(String namespace,String path){
            creations++;
            if(throwNow || path==null || path.indexOf('!')>=0) throw new IllegalArgumentException("Invalid slot");
            return new Location(namespace+":"+path+suffix);
        }
    }
    public record Key(Location id) {public Location location(){return id;}}
    public static final class Tags {
        static int created, loaderCaseCreates;
        static final Map<Location,Key> interned=new HashMap<>();
        static boolean unstable;
        public static Key create(Location loc){
            created++;
            if("curios:loader_case".equals(loc.value))loaderCaseCreates++;
            return unstable?new Key(loc):interned.computeIfAbsent(loc,Key::new);
        }
    }
    public record TypeKey(int n) {}
    public interface Registry extends Iterable<TypeKey> {}
    public static class Types {
        static final List<TypeKey> keys=new ArrayList<>();
        public static final Registry DATA_COMPONENT_TYPE=keys::iterator;
    }
    public interface Context {}
    public interface Flags {}
    public static class Player {}
    public interface Attribute {
        static Attribute of(Player who,Context c,Flags f){return new Attribute(){};}
    }
    public interface Dynamic { void addTooltips(ItemStack stack,Consumer<String> messages,Attribute context); }
    public interface Components { Set<TypeKey> keySet(); }
    public static class Patched implements Components {
        final Map<TypeKey,Object> values=new LinkedHashMap<>();
        int mode;
        public Set<TypeKey> keySet(){
            if(mode==1)throw new UnsupportedOperationException("unknown map");
            if(mode==2)return Set.of();
            return values.keySet();
        }
    }
    public static class ItemStack {
        final Set<String> tags=new HashSet<>();
        final List<String> checks=new ArrayList<>();
        final Patched data=new Patched();
        long gets;
        boolean unknown;
        public boolean is(Key key){checks.add(key.id.value);return tags.contains(key.id.value);}
        public Object get(TypeKey type){gets++;return data.values.get(type);}
        public Components getComponents(){return unknown?() -> Set.of():data;}
    }

    private static ClassNode read(String name,int flags)throws Exception{
        var c=new ClassNode();
        new ClassReader(name).accept(c,flags);
        return c;
    }
    static void test(boolean condition){if(!condition)throw new AssertionError("Tooltip mismatch");}
    static void applySlots(ClassNode n)throws Exception {
        var patch=new SlotTagPatch();
        patch.tagKey(read("net/minecraft/tags/TagKey",ClassReader.EXPAND_FRAMES));
        patch.itemTags(read("net/minecraft/tags/ItemTags",ClassReader.EXPAND_FRAMES));
        patch.apply(n);
    }
    static void reject(ClassNode n,boolean slot)throws Exception{
        try{if(slot)applySlots(n);else TooltipPatch.applyComponents(n);}
        catch(IllegalStateException expected){return;}
        throw new AssertionError("Accepted modified handler");
    }
    private Class<?> build(boolean slot,boolean patch,int flags)throws Exception{
        String owner=slot?CURIOS:ASTRAL;
        var n=read(owner,flags);
        if(patch){
            if(slot)applySlots(n);else TooltipPatch.applyComponents(n);
            reject(n,slot);
            var clone=read(owner,flags);
            clone.methods.getFirst().instructions.insert(new InsnNode(NOP));
            reject(clone,slot);
        }
        var types=Map.ofEntries(
            Map.entry("top/theillusivec4/curios/api/SlotResult",SlotResult.class),
            Map.entry("top/theillusivec4/curios/api/SlotContext",SlotContext.class),
            Map.entry("net/minecraft/world/item/ItemStack",ItemStack.class),
            Map.entry("net/minecraft/world/item/Item$TooltipContext",Context.class),
            Map.entry("net/minecraft/world/entity/player/Player",Player.class),
            Map.entry("net/minecraft/world/item/TooltipFlag",Flags.class),
            Map.entry("net/minecraft/tags/TagKey",Key.class),
            Map.entry("net/minecraft/tags/ItemTags",Tags.class),
            Map.entry("net/minecraft/resources/ResourceLocation",Location.class),
            Map.entry("net/minecraft/core/registries/BuiltInRegistries",Types.class),
            Map.entry("net/minecraft/core/Registry",Registry.class),
            Map.entry("net/minecraft/core/component/DataComponentType",TypeKey.class),
            Map.entry("net/minecraft/core/component/DataComponentMap",Components.class),
            Map.entry("net/minecraft/core/component/PatchedDataComponentMap",Patched.class),
            Map.entry("net/neoforged/neoforge/common/util/AttributeTooltipContext",Attribute.class),
            Map.entry("hellfirepvp/astralsorcery/common/component/DynamicTooltipComponent",Dynamic.class));
        var mapping=new HashMap<String,String>();
        types.forEach((name,cls)->mapping.put(name,org.objectweb.asm.Type.getInternalName(cls)));
        var out=new ClassWriter(0);
        var remapper=new ClassRemapper(out,new SimpleRemapper(mapping));
        remapper.visit(V21,ACC_PUBLIC|ACC_SUPER,owner,null,"java/lang/Object",null);
        for(var m:n.methods){
            if(m.name.equals("lambda$static$8"))m.access=ACC_PUBLIC|ACC_STATIC;
            if(m.name.startsWith("fastdfu$") || m.name.equals("lambda$static$8") ||
                    m.name.equals("addComponentTooltip") || m.name.equals("lambda$addComponentTooltip$0"))m.accept(remapper);
        }
        remapper.visitEnd();
        byte[] data=out.toByteArray();
        return defineClass(null,data,0,data.length);
    }
    static Method slot(boolean p,int flags)throws Exception{
        return new CheckTooltips().build(true,p,flags).getMethod("lambda$static$8",SlotResult.class);
    }
    static Object invoke(Method test,SlotResult entry)throws Exception{
        try{return test.invoke(null,entry);}
        catch(InvocationTargetException ex){return ex.getCause().toString();}
    }
    private Object foreignKey()throws Exception{
        // Define a distinct class with exactly the same binary name as the remapped TagKey.
        // It has no connection to the application loader's Key beyond the shared name.
        String name=org.objectweb.asm.Type.getInternalName(Key.class);
        var out=new ClassWriter(0);
        out.visit(V21,ACC_PUBLIC|ACC_FINAL|ACC_SUPER,name,null,"java/lang/Object",null);
        var init=out.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        init.visitCode();
        init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        init.visitInsn(RETURN);init.visitMaxs(1,1);init.visitEnd();out.visitEnd();
        byte[] data=out.toByteArray();
        return defineClass(null,data,0,data.length).getConstructor().newInstance();
    }
    static void loaderGuard(Method before,Method after,int flags)throws Exception{
        String path="loader_case";
        if(flags==0){
            Object foreign=new CheckTooltips().foreignKey();
            Class<?> type=foreign.getClass();
            test(type.getName().equals(Key.class.getName()) && type.getClassLoader()!=Key.class.getClassLoader());
            SlotTags.remember(path,foreign);
            test(SlotTags.find(path,type)==foreign);
        }
        test(SlotTags.find(path,Key.class)==null);
        var stack=new ItemStack();
        var input=new SlotResult(new SlotContext(path),stack);
        stack.tags.add("curios:"+path);
        Object original=invoke(before,input);
        var order=List.copyOf(stack.checks);
        stack.checks.clear();
        int created=Tags.loaderCaseCreates;
        test(Boolean.TRUE.equals(original)&&original.equals(invoke(after,input)));
        test(stack.checks.equals(order)&&Tags.loaderCaseCreates==created+1&&Stats.SLOT_MISMATCH.count()==0);
    }
    static void tags(int flags)throws Exception {
        boolean verify=Boolean.getBoolean("fastdfucodecs.verifyTooltips");
        test(Options.VERIFY_SLOT_TAGS==verify);
        var before=slot(false,flags);
        var after=slot(true,flags);
        var stack=new ItemStack();
        int n=0;
        long hits=Stats.SLOT_HIT.count();
        int beforeCreates=0,afterCreates=0;
        for(String path:new String[]{"belt","ring","ring","curio","a.b-1/c","",null,"bad!","UPPER","a".repeat(150)}){
            var result=new SlotResult(new SlotContext(path),stack);
            for(int mask=0;mask<8;mask++){
                stack.tags.clear();
                if((mask&1)!=0)stack.tags.add("curios:"+path);
                if((mask&2)!=0)stack.tags.add("curios:curio");
                stack.checks.clear();
                int locations=Location.creations,keys=Tags.created;
                Object expected=invoke(before,result);
                int count=Location.creations-locations;
                beforeCreates+=Tags.created-keys;
                locations=Location.creations;keys=Tags.created;
                var calls=List.copyOf(stack.checks);
                stack.checks.clear();
                test(expected.equals(invoke(after,result)) && calls.equals(stack.checks));
                test(count==Location.creations-locations);
                afterCreates+=Tags.created-keys;
                n++;
            }
        }
        test(Stats.SLOT_HIT.count()>hits);
        test(verify?beforeCreates==afterCreates:beforeCreates>afterCreates);
        var remapped=new SlotResult(new SlotContext("ring"),stack);
        stack.tags.clear();stack.tags.add("curios:ring-changed");
        Location.suffix="-changed";
        test(invoke(before,remapped).equals(true)&&invoke(after,remapped).equals(true));
        Location.suffix="";
        Location.throwNow=true;
        test(invoke(before,remapped).equals(invoke(after,remapped)));
        Location.throwNow=false;
        loaderGuard(before,after,flags);
        for(int i=0;i<400;i++){
            var entry=new SlotResult(new SlotContext("slot"+i),stack);
            test(invoke(before,entry).equals(invoke(after,entry)));
        }
        test(Stats.SLOT_STORE.count()==256);
        test(Stats.SLOT_MISMATCH.count()==0);
        if(verify && flags==ClassReader.EXPAND_FRAMES){
            test(Stats.SLOT_VERIFIED.count()>0);
            var previous=System.err;
            var redirected=new java.io.PrintStream(java.io.OutputStream.nullOutputStream()){
                int warnings;
                @Override public void println(String text){
                    if(!text.startsWith("[fastdfucodecs] slot tag changed")){previous.println(text);return;}
                    warnings++;
                    test(SlotTags.find("ring",Key.class)==null);
                    throw new IllegalStateException("simulated diagnostic sink failure");
                }
            };
            try{
                System.setErr(redirected);
                Tags.unstable=true;
                test(invoke(before,remapped).equals(invoke(after,remapped)));
            }finally{
                Tags.unstable=false;
                System.setErr(previous);
                redirected.close();
            }
            test(redirected.warnings==1 && Stats.SLOT_MISMATCH.count()==1 && SlotTags.find("ring",Key.class)==null);
            long saved=Stats.SLOT_HIT.count();
            int prior=Tags.created;
            for(int i=0;i<5;i++)invoke(after,remapped);
            test(Tags.created==prior+10 && Stats.SLOT_HIT.count()==saved && SlotTags.find("ring",Key.class)==null);
        }
        System.out.println("flags="+flags+" slot_checks="+(n+400)+" cache_keys="+Stats.SLOT_STORE.count()+
                " live_membership=true invalid_keys=true before_creates="+beforeCreates+" after_creates="+afterCreates+
                " validated=true remapped=true gate_diagnostic="+verify+" mismatches=0");
    }
    static Method tooltip(boolean patch,int flags)throws Exception{
        return new CheckTooltips().build(false,patch,flags).getMethod("addComponentTooltip",
            ItemStack.class,Context.class,Consumer.class,Player.class,Flags.class);
    }
    static List<String> run(Method method,int mode,int seed)throws Exception {
        var s=new ItemStack();
        s.unknown=mode==3;
        s.data.mode=mode;
        var rand=new Random(seed);
        for(int i=0;i<8;i++)s.data.values.put(Types.keys.get(rand.nextInt(200)),"other");
        if(mode!=0){
            s.data.values.put(Types.keys.get(230),(Dynamic)(stack,log,ctx)->log.accept("last"));
            s.data.values.put(Types.keys.get(120),(Dynamic)(stack,log,ctx)->{
                log.accept("first");
                stack.data.values.put(Types.keys.get(180),(Dynamic)(a,b,c)->b.accept("inserted"));
                if(seed%5==0)stack.data.values.remove(Types.keys.get(230));
                if(seed%11==0)throw new IllegalStateException("expected");
            });
        }
        var list=new ArrayList<String>();
        try{method.invoke(null,s,null,(Consumer<String>)list::add,null,null);}
        catch(InvocationTargetException ex){list.add(ex.getCause().toString());}
        test(list.isEmpty()==(mode==0));
        return list;
    }
    static void components(int flags)throws Exception {
        var before=tooltip(false,flags);
        var after=tooltip(true,flags);
        long mismatch=Stats.TOOLTIP_MISMATCH.count(), skips=Stats.TOOLTIP_SKIP.count();
        int n=0;
        for(int mode:new int[]{0,1,3,4})for(int i=0;i<500;i++){
            test(run(before,mode,i).equals(run(after,mode,i)));n++;
        }
        test(Stats.TOOLTIP_MISMATCH.count()==mismatch && Stats.TOOLTIP_SKIP.count()==skips+500);
        if(Options.VERIFY_TOOLTIPS && flags==ClassReader.EXPAND_FRAMES){
            test(run(before,2,1).equals(run(after,2,1)));
            test(Stats.TOOLTIP_MISMATCH.count()==mismatch+1);
            test(ComponentTooltips.bypass());
            test(run(before,0,1).equals(run(after,0,1)) && Stats.TOOLTIP_SKIP.count()==skips+500);
        }
        System.out.println("flags="+flags+" component_checks="+n+" original_order=true mutation=true exceptions=true"+
                " unknown_fallback=true verify="+Options.VERIFY_TOOLTIPS+" mismatches=0");
    }
    public static void main(String[] args)throws Exception{
        test(SlotTagPatch.available()&&TooltipPatch.componentsAvailable()&&Options.DIAGNOSTICS);
        for(int i=0;i<500;i++)Types.keys.add(new TypeKey(i));
        for(int flags:new int[]{0,ClassReader.EXPAND_FRAMES}){
            if(Options.SLOT_TAGS)tags(flags);
            if(Options.COMPONENT_TOOLTIPS)components(flags);
        }
        if(Options.SLOT_TAGS && Boolean.getBoolean("fastdfucodecs.verifyTooltips"))
            test(Stats.SLOT_VERIFIED.count()>0 && Stats.SLOT_MISMATCH.count()==1);
        System.out.println("modified_rejected=true duplicate_rejected=true");
    }
}

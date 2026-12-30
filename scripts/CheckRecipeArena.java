package dev.fastdfu.transform;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Offline Fettle 0.1.0 differential. Read both real class resources, never start
 * FML. Only OUR API doubles are renamed. Both real nestmates keep their names,
 * method descriptors, frames, instructions, and private cross-nest accesses.
 */
@SuppressWarnings("deprecation")
public final class CheckRecipeArena {
    private static final String OUT="com/tkisor/fettle/recipe/RecipeIndex", IN=OUT+"$TypeIndex";
    private static final String ITEM="net/minecraft/world/item/", CRAFT=ITEM+"crafting/";
    private static final String MULTI="com/google/common/collect/Multimap", INPUT=CRAFT+"RecipeInput";
    private static final String PAGES="fastdfu$pages";
    private static final int LIMIT=131072, GROUP=1024;
    private static final AtomicInteger queries=new AtomicInteger(), failures=new AtomicInteger();
    private static int rejects, paged, dense, builds;
    private static final RuntimeException STOP=new IllegalArgumentException("injected");
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}

    // Use one shared API loader, so identity tests pass the VERY SAME input,
    // stack, key, recipe and error objects to the two isolated implementations.
    public interface Api {
        Object key();
        Object stack(int id,Object key,boolean empty);
        Object input(int size,Object... slots);
        Object recipe(int id,int kind,Object... slots);
        Object type();
        Object source(Map<Object,List<Object>> entries);
    }
    public static final class Item {
        public int hashCode(){throw new AssertionError("item hashCode");}
        public boolean equals(Object x){throw new AssertionError("item equals");}
    }
    public static final class ItemStack {
        public final int id;
        public final Item key;
        public final boolean empty;
        public ItemStack(int id,Object key,boolean empty){this.id=id;this.key=(Item)key;this.empty=empty;}
        public boolean isEmpty(){event("empty"+id);return empty;}
        public Item getItem(){event("key"+id);return key;}
    }
    public interface RecipeInput {int size();ItemStack getItem(int i);}
    public static final class Slots implements RecipeInput {
        public final Object[] values;
        public final int n;
        public Slots(int n,Object[] values){this.n=n;this.values=values;}
        public int size(){event("size");return n;}
        public ItemStack getItem(int i){event("slot"+i);return (ItemStack)values[i];}
    }
    public static final class FettleConfig {
        public static boolean bitsetIndexEnabled(){return event("enabled");}
        public static boolean strictVanillaSerializersOnly(){event("strict");return false;}
    }
    public interface Multimap { Map<?,?> asMap(); }
    public static final class Source implements Multimap {
        public final Map<?,?> entries;
        public Source(Map<?,?> entries){this.entries=entries;}
        public Map<?,?> asMap(){event("asMap");return entries;}
    }
    public interface RecipeType {}
    public static final class Key implements RecipeType {}
    public interface Registry { ResourceLocation getKey(Object obj); }
    public static final class BuiltInRegistries { public static Registry RECIPE_SERIALIZER; }
    public static final class ResourceLocation {
        public String getNamespace(){throw new AssertionError("unexpected registry access");}
    }
    public interface RecipeSerializer {}
    public static final class Ingredient {
        public final ItemStack[] values;
        public final boolean empty;
        public Ingredient(Object[] stacks,boolean empty){
            values=Arrays.copyOf(stacks,stacks.length,ItemStack[].class);
            this.empty=empty;
        }
        public ItemStack[] getItems(){event("items");return values;}
        public boolean isEmpty(){event("ingredientEmpty");return empty;}
    }
    public static final class NonNullList {
        public final Object[] entries;
        public NonNullList(Object... entries){this.entries=entries;}
        public boolean isEmpty(){event("listEmpty");return entries.length==0;}
        public int size(){event("listSize");return entries.length;}
        public Object get(int i){event("listGet"+i);return entries[i];}
    }
    public interface Recipe {
        boolean isSpecial();
        boolean isIncomplete();
        NonNullList getIngredients();
        RecipeSerializer getSerializer();
    }
    public static final class Data implements Recipe {
        public final int kind;
        public final NonNullList ingredients;
        public Data(int k,Object[] entries){
            kind=k;
            ingredients=switch(k){
                case 4 -> null;
                case 5 -> new NonNullList((Object)null);
                case 6 -> new NonNullList(new Ingredient(entries,true));
                case 7 -> new NonNullList(new Ingredient(new Object[0],false));
                case 8 -> new NonNullList();
                case 9 -> new NonNullList(new Ingredient(entries,false),new Ingredient(entries,false));
                default -> new NonNullList(new Ingredient(entries,false));
            };
        }
        public boolean isSpecial(){event("special");return kind==1;}
        public boolean isIncomplete(){event("incomplete");return kind==2;}
        public NonNullList getIngredients(){event("ingredients");return ingredients;}
        public RecipeSerializer getSerializer(){throw new AssertionError("unexpected serializer access");}
    }
    public static final class RecipeHolder {
        public final int id;
        public final Recipe data;
        public RecipeHolder(int id,int kind,Object[] entries){
            this.id=id;
            this.data=kind==3?null:new Data(kind,entries);
        }
        public Recipe value(){event("recipe"+id);return data;}
    }
    public static final class Factory implements Api {
        public Object key(){return new Item();}
        public Object stack(int id,Object key,boolean empty){return new ItemStack(id,key,empty);}
        public Object input(int n,Object... entries){return new Slots(n,entries);}
        public Object recipe(int id,int k,Object... entries){return new RecipeHolder(id,k,entries);}
        public Object type(){return new Key();}
        public Object source(Map<Object,List<Object>> entries){return new Source(entries);}
    }

    private static final class Memory extends ClassLoader {
        private final Map<String,byte[]> defs=new HashMap<>();
        Memory(ClassLoader parent){super(parent);}
        void put(String name,byte[] raw){defs.put(name.replace('/','.'),raw);}
        @Override protected synchronized Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
            byte[] raw=defs.get(name);
            if(raw==null)return super.loadClass(name,resolve);
            Class<?> c=findLoadedClass(name);
            if(c==null)c=defineClass(name,raw,0,raw.length);
            if(resolve)resolveClass(c);
            return c;
        }
        Class<?> get(String name)throws Exception{return loadClass(name.replace('/','.'));}
    }
    private static Api api;
    private static Memory shared;
    private static void doubles()throws Exception{
        shared=new Memory(CheckRecipeArena.class.getClassLoader());
        var names=new HashMap<String,String>();
        for(Class<?> t:List.of(Item.class,ItemStack.class,RecipeInput.class,Slots.class,FettleConfig.class,
                Multimap.class,Source.class,RecipeType.class,Key.class,Registry.class,BuiltInRegistries.class,
                ResourceLocation.class,RecipeSerializer.class,Ingredient.class,NonNullList.class,Recipe.class,
                Data.class,RecipeHolder.class,Factory.class)){
            String prefix=switch(t.getSimpleName()){
                case "Item","ItemStack" -> ITEM;
                case "RecipeInput","Ingredient","RecipeType","Recipe","RecipeHolder","RecipeSerializer" -> CRAFT;
                case "FettleConfig" -> "com/tkisor/fettle/config/";
                case "Multimap" -> "com/google/common/collect/";
                case "Registry","NonNullList" -> "net/minecraft/core/";
                case "BuiltInRegistries" -> "net/minecraft/core/registries/";
                case "ResourceLocation" -> "net/minecraft/resources/";
                default -> "check/arena/";
            };
            names.put(Type.getInternalName(t),prefix+t.getSimpleName());
        }
        var remap=new SimpleRemapper(names);
        for(var entry:names.entrySet()){
            var node=new ClassNode();
            new ClassReader(resource(entry.getKey())).accept(new ClassRemapper(node,remap),0);
            node.nestHostClass=null;
            node.innerClasses.clear();
            shared.put(entry.getValue(),bytes(node));
        }
        api=(Api)shared.get("check/arena/Factory").getConstructor().newInstance();
        check(api.getClass().getClassLoader()==shared,"shared API loader");
    }
    private static byte[] resource(String name)throws IOException{
        try(var in=CheckRecipeArena.class.getClassLoader().getResourceAsStream(name+".class")){
            if(in==null)throw new AssertionError("missing class "+name);
            return in.readAllBytes();
        }
    }
    private static byte[] outer,inner;
    private static ClassNode read(byte[] raw,int flags){
        var c=new ClassNode();
        new ClassReader(raw).accept(c,flags);
        return c;
    }
    private static byte[] bytes(ClassNode c){
        var out=new ClassWriter(0);
        c.accept(out);
        return out.toByteArray();
    }

    private static MethodNode method(ClassNode c,String name){
        return c.methods.stream().filter(m->name.equals(m.name)).findFirst().orElseThrow();
    }
    private static FieldNode field(ClassNode c,String name){
        return c.fields.stream().filter(f->name.equals(f.name)).findFirst().orElseThrow();
    }
    private static void reject(ClassNode c,Runnable op,String why){
        byte[] before=bytes(c);
        try{op.run();throw new AssertionError("accepted "+why);}
        catch(IllegalStateException expected){
            check(Arrays.equals(before,bytes(c)),"partial mutation "+why);
            rejects++;
        }
    }
    private static void refuse(int flags,boolean host,Consumer<ClassNode> edit,String why){
        var p=new FettlePatch();
        var a=read(outer,flags);var b=read(inner,flags);
        if(host){
            edit.accept(a);
            reject(a,()->p.outer(a),why);
        }else{
            p.outer(a);
            edit.accept(b);
            reject(b,()->p.apply(b),why);
        }
        var clean=read(inner,flags);
        reject(clean,()->p.apply(clean),"failed guard reused");
    }
    private static void negatives(int flags){
        var a=read(outer,flags);var b=read(inner,flags);
        var early=new FettlePatch();
        reject(b,()->early.apply(b),"inner first");
        reject(a,()->early.outer(a),"retry after bad order");
        var twice=new FettlePatch();
        twice.outer(a);
        reject(a,()->twice.outer(a),"duplicate outer");
        reject(b,()->twice.apply(b),"inner after duplicate");
        for(String name:List.of("build","indexable")){
            refuse(flags,true,c->method(c,name).instructions.insert(new InsnNode(NOP)),name);
        }
        refuse(flags,true,c->c.name+="Other","outer owner");
        refuse(flags,true,c->c.nestMembers.remove(IN),"missing nest member");
        refuse(flags,false,c->c.name+="Other","inner owner");
        refuse(flags,false,c->c.nestHostClass=OUT+"Other","wrong nest");
        refuse(flags,false,c->c.version=V20,"version");
        for(String name:List.of("arena","unindexed","itemSlice","words","itemCount","ordered")){
            refuse(flags,false,c->field(c,name).access|=ACC_STATIC,"static "+name);
        }
        refuse(flags,false,c->field(c,"arena").desc="[I","arena descriptor");
        refuse(flags,false,c->c.fields.add(new FieldNode(ACC_PRIVATE,PAGES,"Ljava/lang/Object;",null,null)),"field collision");
        for(String name:List.of("<init>","finish","mark","candidates","words")){
            refuse(flags,false,c->method(c,name).instructions.insert(new InsnNode(NOP)),name);
            refuse(flags,false,c->method(c,name).access|=ACC_SYNCHRONIZED,"access "+name);
        }
        refuse(flags,false,c->c.methods.remove(method(c,"mark")),"missing mark");
        refuse(flags,false,c->c.methods.add(method(c,"finish")),"duplicate finish");
        refuse(flags,false,c->{
            var m=method(c,"candidates");
            var node=Arrays.stream(m.instructions.toArray()).filter(i->i.getOpcode()==INVOKESTATIC).findFirst().orElseThrow();
            ((MethodInsnNode)node).name="other";
        },"config target");
        refuse(flags,false,c->{
            var m=method(c,"mark");
            var node=Arrays.stream(m.instructions.toArray()).filter(i->i.getOpcode()==LOR).findFirst().orElseThrow();
            m.instructions.set(node,new InsnNode(LXOR));
        },"mark opcode");
    }
    private static byte[] transform(int flags){
        var p=new FettlePatch();
        var a=read(outer,flags);var b=read(inner,flags);
        var before=bytes(a);
        p.outer(a);
        check(Arrays.equals(before,bytes(a)),"outer edited");
        p.apply(b);
        check(Arrays.equals(before,bytes(a)),"outer edited during inner patch");
        var extra=field(b,PAGES);
        check(extra.desc.equals("Ldev/fastdfu/RecipeArena;") && extra.access==(ACC_PRIVATE|ACC_SYNTHETIC),"pages field");
        byte[] result=bytes(b);
        check(!Arrays.equals(result,inner),"no transformation");
        var clean=read(inner,flags);
        reject(clean,()->p.apply(clean),"applied guard reused");
        var again=new FettlePatch();
        again.outer(read(outer,flags));
        reject(b,()->again.apply(b),"already patched class");
        return result;
    }
    private static Field field(Class<?> type,String name)throws Exception{
        Field f=type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private static Method method(Class<?> type,String name,Class<?>... args)throws Exception{
        Method m=type.getDeclaredMethod(name,args);
        m.setAccessible(true);
        return m;
    }
    private static final class Side {
        final Constructor<?> create;
        final Method finish,mark,words,query,build,type;
        final Field ordered,map,count,arena,unindexed,pages;
        Side(byte[] image,boolean patched)throws Exception{
            var loader=new Memory(shared);
            loader.put(OUT,outer);
            loader.put(IN,image);
            var host=loader.get(OUT);var part=loader.get(IN);
            check(part.getNestHost()==host && host.getClassLoader()==loader,"nest loader");
            create=part.getDeclaredConstructor(List.class);create.setAccessible(true);
            finish=method(part,"finish");
            mark=method(part,"mark",int.class,int.class);
            words=method(part,"words");
            query=method(part,"candidates",shared.get(INPUT),long[].class);
            build=method(host,"build",shared.get(MULTI));
            type=method(host,"type",shared.get(CRAFT+"RecipeType"));
            ordered=field(part,"ordered");map=field(part,"itemSlice");count=field(part,"itemCount");
            arena=field(part,"arena");unindexed=field(part,"unindexed");
            pages=patched?field(part,PAGES):null;
        }
    }
    private static Side left,right;
    private static final class Trace {
        final boolean enabled;
        final int failAt;
        final List<String> events=new ArrayList<>();
        final List<long[]> partial=new ArrayList<>();
        final long[] scratch;
        final Runnable onSecond;
        Trace(boolean enabled,int failAt,long[] scratch,Runnable onSecond){
            this.enabled=enabled;this.failAt=failAt;this.scratch=scratch;this.onSecond=onSecond;
        }
    }
    private static final ThreadLocal<Trace> ACTIVE=new ThreadLocal<>();
    public static boolean event(String name){
        var t=ACTIVE.get();
        if(t==null)throw new AssertionError("callback outside invocation");
        t.events.add(name);
        if(t.scratch!=null)t.partial.add(t.scratch.clone());
        if(t.events.size()==t.failAt)throw STOP;
        if(name.equals("slot1") && t.onSecond!=null)t.onSecond.run();
        return t.enabled;
    }
    private record Outcome(Object value,Throwable thrown,Trace t){}
    private static Outcome call(Trace t,Method m,Object target,Object... args)throws Exception{
        check(ACTIVE.get()==null,"nested trace");
        ACTIVE.set(t);
        try{return new Outcome(m.invoke(target,args),null,t);}
        catch(InvocationTargetException e){
            if(e.getCause() instanceof Error error)throw error;
            return new Outcome(null,e.getCause(),t);
        }finally{ACTIVE.remove();}
    }
    private static void same(Outcome a,Outcome b,Class<? extends Throwable> expected,String label){
        check(a.t.events.equals(b.t.events),label+" callback order/count");
        check(Arrays.deepEquals(a.t.partial.toArray(),b.t.partial.toArray()),label+" callback timing");
        if(a.t.failAt>0){
            check(a.thrown==STOP && b.thrown==STOP && a.t.events.size()==a.t.failAt,label+" callback identity");
        }else if(expected==null){
            if(a.thrown!=null)throw new AssertionError(label+" unexpected original exception",a.thrown);
            if(b.thrown!=null)throw new AssertionError(label+" unexpected patched exception",b.thrown);
        }else{
            check(a.thrown!=null && b.thrown!=null && a.thrown.getClass()==expected &&
                  b.thrown.getClass()==expected,label+" exception class");
        }
        if(a.thrown!=null)failures.incrementAndGet();
    }
    private static Trace basic(){return new Trace(true,0,null,null);}
    private static long[] seed(int n){
        if(n<0)return null;
        var values=new long[n];
        for(int i=0;i<n;i++)values[i]=0x7b87_3da1_fedb_4285L^(i*0x8feedL);
        return values;
    }

    private static long[][][] rows(Object table)throws Exception{
        return (long[][][])field(table.getClass(),"rows").get(table);
    }
    private static long[] row(long[][][] root,int id){
        long[][] group=root[id/GROUP];
        return group==null?null:group[id%GROUP];
    }

    // Decode each raw row without invoking merge(), word() or rowAt().
    private static int inspect(Object table,long[] plain,int words)throws Exception{
        Class<?> type=table.getClass();
        int stride=words<=2048?words:1024;
        int count=1+(plain.length-1)/stride;
        check(field(type,"length").getInt(table)==plain.length,"arena length");
        check(field(type,"stride").getInt(table)==stride,"row stride");
        check(field(type,"GROUP_SHIFT").getInt(null)==10,"group size");
        long[] mirror=(long[])field(type,"verify").get(table);
        check((mirror!=null)==dev.fastdfu.Options.VERIFY_RECIPE_ARENA,"unexpected shadow mode");
        if(mirror!=null)check(Arrays.equals(mirror,plain),"shadow differs from original");
        long[][][] root=rows(table);
        check(root.length==1+(count-1)/GROUP,"group count");
        var identities=new IdentityHashMap<Object,Boolean>();
        int touched=0;
        for(int g=0;g<root.length;g++){
            long[][] group=root[g];
            int span=Math.min(GROUP,count-g*GROUP);
            if(group!=null)check(group.length==span && identities.put(group,true)==null,"aliased or oversized group");
            int prior=touched;
            for(int slot=0;slot<span;slot++){
                long[] data=group==null?null:group[slot];
                int base=(g*GROUP+slot)*stride, valid=Math.min(stride,plain.length-base);
                int expected=0;
                for(int i=0;i<valid;i++)if(plain[base+i]!=0)expected++;
                check((data!=null)==(expected!=0),"missing or eager row");
                if(data==null)continue;
                touched++;
                check(identities.put(data,true)==null,"aliased row");
                if(data.length==stride){
                    check(Arrays.equals(plain,base,base+valid,data,0,valid),"dense row contents");
                    for(int i=valid;i<stride;i++)check(data[i]==0,"dense tail padding");
                }else{
                    check(data.length>=3 && data.length<stride && data.length%2==1,"sparse capacity");
                    int n=(int)data[0];
                    check(n==expected && n<=data.length/2,"sparse pair count");
                    long previous=-1;
                    for(int i=0;i<n;i++){
                        long offset=data[1+2*i], mask=data[2+2*i];
                        check(offset>previous && offset<valid,"sparse key bounds/order");
                        check(mask!=0 && plain[base+(int)offset]==mask,"sparse mask");
                        previous=offset;
                    }
                    check((data[0]>>>32)==previous,"sparse last key");
                }
            }
            check((group!=null)==(touched!=prior),"eager group");
        }
        return touched;
    }

    // A value-only comparison misses replacing a row with an equal array,
    // creating a bucket on a miss, or converting sparse data during a read.
    private static final class ReadGuard {
        final Object owner;
        final long[][][] root, groups, refs, data;
        final long pages=stat("PAGES"), words=stat("PAGE_WORDS"), marks=stat("MARK_CHECK");
        ReadGuard(Graph graph)throws Exception{
            owner=right.pages.get(graph.b);
            root=rows(owner);
            groups=root.clone();
            refs=new long[root.length][][];
            data=new long[root.length][][];
            for(int g=0;g<root.length;g++)if(root[g]!=null){
                refs[g]=root[g].clone();
                data[g]=new long[root[g].length][];
                for(int i=0;i<refs[g].length;i++)if(refs[g][i]!=null)data[g][i]=refs[g][i].clone();
            }
        }
        void unchanged(Graph graph)throws Exception{
            check(right.pages.get(graph.b)==owner && rows(owner)==root,"read replaced table");
            for(int g=0;g<root.length;g++){
                check(groups[g]==root[g],"read replaced or allocated a group");
                if(groups[g]!=null)for(int i=0;i<refs[g].length;i++)
                    check(refs[g][i]==root[g][i] && Arrays.equals(root[g][i],data[g][i]),"read changed a row");
            }
            check(pages==stat("PAGES") && words==stat("PAGE_WORDS") && marks==stat("MARK_CHECK"),
                    "read allocated or marked a row");
        }
    }

    private static final class Graph {
        final Object a,b;
        final Map<Object,Integer> mapA,mapB;
        @SuppressWarnings("unchecked")
        Graph(Object a,Object b)throws Exception{
            this.a=a;this.b=b;
            mapA=(Map<Object,Integer>)left.map.get(a);
            mapB=(Map<Object,Integer>)right.map.get(b);
            check(mapA instanceof IdentityHashMap && mapB instanceof IdentityHashMap && mapA!=mapB,"identity maps");
        }
        Graph(List<?> order)throws Exception{
            this(left.create.newInstance(order),right.create.newInstance(order));
            check(left.ordered.get(a)==order && right.ordered.get(b)==order,"order identity");
        }
        int words()throws Exception{
            int w=(int)left.words.invoke(a);
            check(w==(int)right.words.invoke(b),"word count");
            return w;
        }
        void bind(Object key,int row){mapA.put(key,row);mapB.put(key,row);}
        void finish(int rows,Class<? extends Throwable> expected)throws Exception{
            left.count.setInt(a,rows);right.count.setInt(b,rows);
            var x=call(basic(),left.finish,a);var y=call(basic(),right.finish,b);
            same(x,y,expected,"finish");
            check(x.t.events.isEmpty(),"extra finish callbacks");
        }
        void mark(int recipe,int slice,Class<? extends Throwable> expected)throws Exception{
            var x=call(basic(),left.mark,a,recipe,slice);
            var y=call(basic(),right.mark,b,recipe,slice);
            same(x,y,expected,"mark("+recipe+","+slice+")");
            check(x.t.events.isEmpty(),"extra mark callbacks");
        }
        void mark(int recipe,int slice)throws Exception{mark(recipe,slice,null);}
        long[] unindexed()throws Exception{return (long[])left.unindexed.get(a);}
        void unindexed(int at,long value)throws Exception{
            unindexed()[at]=value;
            ((long[])right.unindexed.get(b))[at]=value;
        }
        int layout(boolean expectPages,boolean fresh)throws Exception{
            int words=words();
            var plain=(long[])left.arena.get(a);
            var flat=(long[])right.arena.get(b);
            var table=right.pages.get(b);
            long[] flags=unindexed();
            check(flags.length==words && Arrays.equals(flags,(long[])right.unindexed.get(b)),"unindexed changed");
            check(left.count.getInt(a)==right.count.getInt(b),"item count");
            if(fresh)check(Arrays.equals(flags,new long[words]),"stale unindexed");
            check((table!=null)==expectPages,"unexpected storage mode");
            if(!expectPages){
                check(Arrays.equals(plain,flat),"dense mismatch");
                dense++;
                return 0;
            }
            check(flat!=null && flat.length==0 && plain.length>=LIMIT,"dense array retained");
            int used=inspect(table,plain,words);
            if(fresh)check(used==0,"eager rows");
            paged++;
            return used;
        }
        Outcome query(Object input,boolean enabled,int n,int stop,Class<? extends Throwable> error,Object remap)throws Exception{
            var first=seed(n);var second=seed(n);
            Trace tx=new Trace(enabled,stop,first,remap==null?null:()->mapA.put(remap,1));
            Trace ty=new Trace(enabled,stop,second,remap==null?null:()->mapB.put(remap,1));
            var x=call(tx,left.query,a,input,first);
            var y=call(ty,right.query,b,input,second);
            same(x,y,error,"candidates");
            check(Arrays.equals(first,second),"scratch contents or partial mutation");
            check(!tx.events.isEmpty() && tx.events.getFirst().equals("enabled") &&
                    Collections.frequency(tx.events,"enabled")==1,"config callback");
            if(x.thrown==null)check(x.value==first && y.value==second,"scratch identity");
            int w=words();
            if(!enabled){
                check(tx.events.equals(List.of("enabled")),"disabled called input");
                if(first!=null && x.thrown==null)for(int i=0;i<n;i++)
                    check(first[i]==(i<w?-1L:0L),"disabled tail");
            }else if(first!=null){
                long[] old=seed(n);
                for(int i=w;i<n;i++)check(first[i]==old[i],"enabled overwrote tail");
            }
            queries.incrementAndGet();
            return x;
        }
        long[] read(Object input)throws Exception{
            return (long[])query(input,true,words(),0,null,null).value;
        }
        void probe(Object input,boolean enabled,int n,Class<? extends Throwable> expected)throws Exception{
            query(input,enabled,n,0,expected,null);
        }
    }
    private static Graph graph(int recipes,int rows,boolean sparse)throws Exception{
        var g=new Graph(Collections.nCopies(recipes,new Object()));
        g.finish(rows,null);
        int w=Math.max(1,(recipes+63)>>>6);
        check(g.words()==w && ((long[])left.arena.get(g.a)).length==Math.max(1,rows)*w,"matrix length");
        g.layout(sparse,true);
        return g;
    }
    private static void callbacks(Graph g)throws Exception{
        int w=g.words();
        Object x=api.key(), y=api.key(), unknown=api.key();
        g.bind(x,0);g.bind(y,1);g.bind(null,2);
        g.unindexed(0,8L);
        g.unindexed(w-1,Long.MIN_VALUE);
        g.mark(4,0);g.mark(65,1);g.mark(0,2);
        Object sx=api.stack(1,x,false), sy=api.stack(2,y,false);
        Object empty=api.stack(3,x,true), miss=api.stack(4,unknown,false), nil=api.stack(5,null,false);
        Object input=api.input(7,null,empty,sx,sx,miss,sy,nil);
        var run=g.query(input,true,w+3,0,null,null);
        check(run.t.events.equals(List.of("enabled","size","slot0","slot1","empty3","slot2","empty1","key1",
                "slot3","empty1","key1","slot4","empty4","key4","slot5","empty2","key2","slot6","empty5","key5")),
                "unexpected original callbacks");
        for(int i=1;i<=run.t.events.size();i++)g.query(input,true,w+3,i,null,null);
        g.query(input,false,w+3,1,null,null);
        for(int n:new int[]{0,1,w-1,w,w+3}){
            var out=g.query(input,true,n,0,n<w?ArrayIndexOutOfBoundsException.class:null,null);
            if(n<w)check(out.t.events.size()==1 && Arrays.equals(out.t.scratch,seed(n)),"short scratch");
            g.probe(null,false,n,null);
        }
        g.probe(input,true,-1,NullPointerException.class);
        g.probe(null,false,-1,NullPointerException.class);
        g.probe(null,true,w+1,NullPointerException.class);
        g.probe(api.input(3,sx),true,w+1,ArrayIndexOutOfBoundsException.class);
        for(int n:new int[]{Integer.MIN_VALUE,-1,0}){
            var emptyInput=api.input(n,sx);
            check(Arrays.equals(g.read(emptyInput),g.unindexed()),"nonpositive input size");
        }
        check(Arrays.equals(g.read(api.input(1,miss)),g.unindexed()),"unknown item");
        var changed=g.query(api.input(2,sx,sx),true,w,0,null,x);
        check((changed.t.scratch[0]&16L)!=0 && (changed.t.scratch[1]&2L)!=0,"live map change");
        check(g.mapA.get(x)==1 && g.mapB.get(x)==1,"callback map visibility");
        g.bind(x,0);
        int count=left.count.getInt(g.a);
        for(int invalid:new int[]{-1,count}){
            g.bind(y,invalid);
            g.probe(api.input(2,sx,sy),true,w+1,ArrayIndexOutOfBoundsException.class);
        }
        g.bind(y,1);
        g.probe(input,true,w,null);
    }
    private static void grid(int words,int rows,boolean sparse,boolean extensive)throws Exception{
        int recipes=(words-1)*64+1;
        var g=graph(recipes,rows,sparse);
        g.unindexed(words-1,0x100);
        List<Object> stack=new ArrayList<>();
        int last=rows-1;
        for(int row:new int[]{0,1,2,15,30,31,32,33,63,64,last-1,last}){
            Object item=api.key();
            g.bind(item,row);
            Object s=api.stack(row,item,false);
            stack.add(s);
            if(row==15)continue; // a completely empty row
            for(int word:new int[]{0,1,3,4,7,8,11,12,15,16,17,30,31,32,33,62,63,64,words-1}){
                if(word>=words)continue;
                int recipe=(word<<6)+((word+row)&63);
                g.mark(recipe,row);g.mark(recipe,row);
                g.mark(word<<6,row);g.mark((word<<6)+63,row);
            }
        }
        int touched=g.layout(sparse,false);
        if(sparse)check(touched>0 && touched<rows,"did not exercise sparse storage");
        var guard=sparse?new ReadGuard(g):null;
        for(Object s:stack)g.read(api.input(1,s));
        check(Arrays.equals(g.read(api.input(1,stack.get(3))),g.unindexed()),"neighbor row leaked bits");
        g.read(api.input(stack.size(),stack.toArray()));
        if(guard!=null)guard.unchanged(g);
        check(g.layout(sparse,false)==touched,"read allocated rows");
        if(extensive)callbacks(g);
        // Original mark checks the final wrapped linear index only.
        g.mark(words*64,0);
        g.mark(words*64,-1);
        g.mark(0,-1,ArrayIndexOutOfBoundsException.class);
        g.mark(-1,0,ArrayIndexOutOfBoundsException.class);
        g.mark(0,rows,ArrayIndexOutOfBoundsException.class);
        g.mark(words*64,last,ArrayIndexOutOfBoundsException.class);
        if(words==64){
            g.mark(-1,-1048575); // negative recipe and row wrap to offset 63
            g.mark(3,Integer.MIN_VALUE);
        }
        g.layout(sparse,false);
    }

    private static void reload()throws Exception{
        for(int n:new int[]{0,1,63,64,65,127,128,129,4095,4096,4097}){
            var g=graph(n,0,false);
            int w=g.words();
            g.unindexed(w-1,Long.MIN_VALUE);
            check(Arrays.equals(g.read(api.input(0)),g.unindexed()),"empty map");
            g.probe(null,false,w+1,null);
        }
        graph(65,-9,false);
        var g=graph(8192,1024,true);
        Object key=api.key(), input=api.input(1,api.stack(1,key,false));
        g.bind(key,0);
        g.mark(42,0);g.unindexed(2,1);
        var old=g.read(input);
        Object first=right.pages.get(g.b);
        g.finish(1<<24,NegativeArraySizeException.class);
        check(first==right.pages.get(g.b) && Arrays.equals(old,g.read(input)),"failed finish lost state");
        g.finish(1024,null);
        g.layout(true,true);
        check(first!=right.pages.get(g.b) && Arrays.equals(g.read(input),new long[128]),"stale table");
        g.mark(2,0);g.finish(3,null);g.layout(false,true);
        check(Arrays.equals(g.read(input),new long[128]),"paged to dense");
        g.mark(3,0);g.finish(1024,null);g.layout(true,true);
        check(Arrays.equals(g.read(input),new long[128]),"dense to paged");
        for(int count:new int[]{1<<25,(1<<25)+1,(1<<25)+1024}){
            var wrap=graph(8192,count,false);
            wrap.bind(key,0);
            if(count==(1<<25)){
                wrap.mark(0,0,ArrayIndexOutOfBoundsException.class);
                wrap.probe(input,true,128,ArrayIndexOutOfBoundsException.class);
            }else{
                wrap.mark(7,0);
                check(wrap.read(input)[0]==128,"wrapped positive length");
            }
        }
        // A wrapped slice can start inside the final row. Observe writes made
        // before the *second* array access runs off the original dense end.
        var partial=graph(65*64,2017,true);
        int length=65*2017;
        int inverse=1;
        for(int i=0;i<5;i++)inverse*=2-65*inverse;
        int row=(length-1)*inverse;
        check(row*65==length-1,"wrapped partial row");
        partial.bind(key,row);partial.mark(64*64+7,2016);
        var result=partial.query(input,true,68,0,ArrayIndexOutOfBoundsException.class,null);
        check(result.t.scratch[0]==128 && result.t.scratch[1]==0,"prefix before bounds error");
        partial.layout(true,false);
    }

    private record Built(Object a,Object b){
        Graph get(Object type,List<Object> expected)throws Exception{
            var x=left.type.invoke(a,type);var y=right.type.invoke(b,type);
            if(expected==null){check(x==null && y==null,"missing type");return null;}
            var g=new Graph(x,y);
            for(Object obj:List.of(left.ordered.get(x),right.ordered.get(y))){
                List<?> order=(List<?>)obj;
                check(order.size()==expected.size(),"recipe count");
                for(int i=0;i<expected.size();i++)check(order.get(i)==expected.get(i),"recipe order");
                try{order.clear();throw new AssertionError("mutable recipe order");}
                catch(UnsupportedOperationException ok){ /* original List.copyOf */ }
            }
            check(g.mapA.size()==g.mapB.size(),"slice count");
            g.mapA.forEach((key,value)->check(value.equals(g.mapB.get(key)),"slice order"));
            return g;
        }
    }
    private static Built build(Object source,boolean inject)throws Exception{
        var x=call(basic(),left.build,null,source);var y=call(basic(),right.build,null,source);
        same(x,y,null,"build");
        check(x.t.events.getFirst().equals("asMap"),"build callback");
        if(inject)for(int stop:new int[]{1,4,x.t.events.size()/2,x.t.events.size()-1}){
            var m=call(new Trace(true,stop,null,null),left.build,null,source);
            var n=call(new Trace(true,stop,null,null),right.build,null,source);
            same(m,n,null,"build injected");
        }
        builds++;
        return new Built(x.value,y.value);
    }
    private static void concurrency(Graph a,Graph b,Object input)throws Exception{
        long[] first=a.read(input), second=b.read(input);
        check(!Arrays.equals(first,second),"independent graphs not distinguishable");
        try(var pool=Executors.newFixedThreadPool(4)){
            var start=new CyclicBarrier(4);
            var jobs=new ArrayList<Future<Void>>();
            for(int i=0;i<4;i++){
                int tid=i;
                jobs.add(pool.submit(()->{
                    start.await(15,TimeUnit.SECONDS);
                    for(int step=0;step<32;step++){
                        boolean old=((step+tid)&1)==0;
                        var graph=old?a:b;
                        long[] answer=graph.read(input);
                        check(Arrays.equals(answer,old?first:second),"concurrent graph leak");
                        Arrays.fill(answer,-1L);
                        if(step%8==0)graph.probe(null,false,graph.words()+1,null);
                    }
                    return null;
                }));
            }
            for(var job:jobs)job.get(30,TimeUnit.SECONDS);
        }
        check(Arrays.equals(a.read(input),first) && Arrays.equals(b.read(input),second),"reader mutated index");
    }
    private static void realBuild()throws Exception{
        var groups=new LinkedHashMap<Object,List<Object>>();
        Object typeA=api.type(),typeB=api.type(), source=api.source(groups);
        Object key=api.key(), sx=api.stack(1,key,false), sy=api.stack(2,api.key(),false);
        Object empty=api.stack(3,key,true);
        var small=new ArrayList<Object>();
        for(int i=0;i<130;i++)small.add(api.recipe(i,i%10,sx,null,empty,sy,sx));
        groups.put(typeA,small);
        Object[] many=new Object[2048];
        many[0]=sx;
        for(int i=1;i<many.length;i++)many[i]=api.stack(10+i,api.key(),false);
        // First and last recipes use real Fettle mark calls. The middle
        // 4031 fall through to unindexed in the original outer build method.
        Object unindexed=api.recipe(7000,3);
        var large=new ArrayList<>(Collections.nCopies(4033,unindexed));
        large.set(0,api.recipe(6000,0,many));
        large.set(4032,api.recipe(6001,9,many[2047],empty,null,many[2047]));
        groups.put(typeB,large);
        var original=build(source,true);
        var tiny=original.get(typeA,small);
        var first=original.get(typeB,large);
        original.get(api.type(),null);
        tiny.layout(false,false);
        check(tiny.words()==3 && tiny.mapA.size()==2,"small build");
        for(int i=0;i<130;i++){
            int kind=i%10;
            check(((tiny.unindexed()[i>>>6]>>>(i&63))&1L)==((kind==0||kind==9)?0L:1L),"unindexed bit "+i);
        }
        tiny.read(api.input(4,sx,sx,empty,sy));
        check(first.words()==64 && first.mapA.size()==2048,"indexed real build");
        check(first.layout(true,false)==first.mapA.size(),"real build row count");
        Object input=api.input(1,sx);
        var bits=first.read(input);
        check(bits[0]==-1L && bits[63]==0,"original recipe rows");
        check(first.read(api.input(1,many[2047]))[63]==1,"last recipe");
        // Reuse the very same source and type keys, but change item numbering
        // and the last recipe. The old index must remain valid after the reload.
        Object last=many[2047];
        many[2047]=many[0];many[0]=last;
        large.set(0,api.recipe(8000,0,many));
        large.set(4032,api.recipe(8001,0,sx));
        groups.remove(typeA);
        var replacement=build(source,false);
        replacement.get(typeA,null);
        var second=replacement.get(typeB,large);
        check(first.mapA.get(key)==0 && second.mapA.get(key)==2047,"reload did not change slices");
        check(second.read(input)[63]==1 && first.read(input)[63]==0,"old index overwritten");
        check(right.pages.get(first.b)!=right.pages.get(second.b),"aliased index storage");
        var oldGuard=new ReadGuard(first);
        var newGuard=new ReadGuard(second);
        concurrency(first,second,input);
        oldGuard.unchanged(first);
        newGuard.unchanged(second);
        first.layout(true,false);second.layout(true,false);
    }

    // Measure the direct, preallocated helper path only. Graph.query deliberately
    // allocates trace arrays, and the diagnostic shadow deliberately copies dst.
    private static volatile long sink;
    private static void mergeBatch(dev.fastdfu.RecipeArena table,long[] dst){
        int n=dst.length;
        long sum=sink;
        for(int i=0;i<100;i++){
            int base=i%5==4?n-1:(i%5)*n;
            dst[0]=i;
            sum+=dev.fastdfu.RecipeArena.merge(table,dst,base,n);
            sum^=dst[0]+dst[n-1];
        }
        sink=sum;
    }
    private static void noTemporaryRows(dev.fastdfu.RecipeArena table,int words){
        if(dev.fastdfu.Options.VERIFY_RECIPE_ARENA)return;
        if(!(java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported() || !bean.isThreadAllocatedMemoryEnabled())return;
        var dst=new long[words];
        for(int i=0;i<4;i++)mergeBatch(table,dst);
        long min=Long.MAX_VALUE;
        for(int i=0;i<6;i++){
            long start=bean.getCurrentThreadAllocatedBytes();
            mergeBatch(table,dst);
            long end=bean.getCurrentThreadAllocatedBytes();
            if(start<0 || end<start)return;
            min=Math.min(min,end-start);
        }
        check(min==0,"normal merge allocated at least "+min+" bytes per batch");
    }

    private static void promotions()throws Exception{
        int words=2048;
        var g=graph(words*64,64,true);
        var table=(dev.fastdfu.RecipeArena)right.pages.get(g.b);
        long[][][] root=rows(table);
        long oldPages=stat("PAGES"), oldWords=stat("PAGE_WORDS");
        long allocated=0;
        int growths=0;
        long[] prior=null;
        for(int k=0;k<words;k++){
            g.mark(k*64,0);
            long[] data=row(root,0);
            if(prior!=data){
                allocated+=data.length;
                if(prior==null)check(data.length<words,"missing sparse start");
                else{
                    check(k==prior.length/2,"premature sparse expansion");
                    if(data.length!=words){
                        check(data.length==2*prior.length-1,"pair capacity did not double");
                        growths++;
                    }
                }
            }
            // At full sparse capacity an equal key must still be an in-place OR.
            g.mark(k*64,0);
            g.mark(k*64+63,0);
            check(row(root,0)==data,"repeated key allocated");
            prior=data;
            if(data.length==words)break;
            check((int)data[0]==k+1 && data[0]>>>32==k && data[2*k+2]==(Long.MIN_VALUE|1L),"repeated sparse key");
        }
        check(growths>0 && prior.length==words,"missing growth or dense conversion");
        g.mark(5,0);
        check(row(root,0)==prior,"dense row reallocated");
        // An older key, including one already in the sparse list, promotes.
        g.mark(3*64+1,1);
        long[] initial=row(root,1);
        allocated+=initial.length;
        g.mark((words-1)*64+63,1);
        g.mark(3*64+2,1);
        long[] denseRow=row(root,1);
        check(denseRow!=initial && denseRow.length==words && denseRow[3]==6 && denseRow[words-1]==Long.MIN_VALUE,
                "out-of-order OR lost a bit");
        allocated+=denseRow.length;
        g.mark(4*64,2);
        g.mark(100*64+9,2);
        allocated+=row(root,2).length;
        check(g.layout(true,false)==3,"promotion touched another row");
        if(dev.fastdfu.Options.DIAGNOSTICS)
            check(stat("PAGES")-oldPages==3 && stat("PAGE_WORDS")-oldWords==allocated,"allocation accounting");

        var guard=new ReadGuard(g);
        Object key=api.key(), input=api.input(1,api.stack(1,key,false));
        for(int id:new int[]{0,1,2,3,63}){
            g.bind(key,id);
            g.read(input);
        }
        var getter=method(table.getClass(),"word",int.class);
        long[] plain=(long[])left.arena.get(g.a);
        for(int id=0;id<4;id++)for(int k:new int[]{0,3,4,5,99,100,101,words-1}){
            int ix=id*words+k;
            check((long)getter.invoke(table,ix)==plain[ix],"word lookup");
        }
        noTemporaryRows(table,words);
        guard.unchanged(g);
    }

    // One Fettle slice spans several storage rows. Its first and last fragments
    // can be shared with other items, even across a directory boundary.
    private static void splitRows()throws Exception{
        int words=2049, count=513, stride=1024, boundary=GROUP*stride;
        var g=graph(words*64,count,true);
        long[][][] root=rows(right.pages.get(g.b));
        int length=words*count, last=length-1, tail=last/stride;
        int across=boundary/words, local=boundary%words;
        check(local!=0 && length%stride>1 && root.length==2,"split row test setup");
        Object key=api.key(), input=api.input(1,api.stack(1,key,false));
        g.bind(key,across);
        g.mark(local*64+5,across);
        var guard=new ReadGuard(g);
        check(root[0]==null && g.read(input)[local]==32,"missing group in a split read");
        guard.unchanged(g);
        g.mark((local-1)*64+1,across);
        // First and last Fettle words of adjacent slices share a physical row.
        g.mark((words-1)*64+2,across);
        g.mark(3,across+1);
        g.mark((words-1)*64+63,count-1);
        check(row(root,tail).length<stride,"short tail should start sparse");
        g.layout(true,false);
        guard=new ReadGuard(g);
        long[] a=g.read(input);
        g.bind(key,across+1);
        long[] b=g.read(input);
        check(a[local-1]==2 && a[local]==32 && a[words-1]==4 && b[0]==8 && b[words-1]==Long.MIN_VALUE,
                "sparse split clipping");
        guard.unchanged(g);
        // The shared row now receives a smaller new key. The final short
        // physical row promotes too, with zero padding past logical length.
        g.mark((words-2)*64+4,across);
        g.mark((words-2)*64+6,count-1);
        check(row(root,boundary/stride).length==stride && row(root,tail).length==stride,"split promotion");
        g.layout(true,false);
        guard=new ReadGuard(g);
        check(g.read(input)[words-2]==64,"dense short tail");
        g.bind(key,across);
        check(g.read(input)[words-2]==16,"dense split clipping");
        g.bind(key,across-1);
        g.read(input);
        guard.unchanged(g);
        // Padding exists physically but remains out of bounds.
        g.mark(words*64,count-1,ArrayIndexOutOfBoundsException.class);
        int inverse=1;
        for(int i=0;i<5;i++)inverse*=2-words*inverse;
        g.bind(key,last*inverse);
        var partial=g.query(input,true,words+1,0,ArrayIndexOutOfBoundsException.class,null);
        check(partial.t.scratch[0]==Long.MIN_VALUE && partial.t.scratch[1]==0,"dense tail partial write");
        guard.unchanged(g);
    }

    private static void nearLimit(boolean verify)throws Exception{
        // Never allow the verifier to materialize this virtual 16 GiB table.
        if(verify || dev.fastdfu.Options.VERIFY_RECIPE_ARENA)return;
        check(dev.fastdfu.RecipeArena.create(Integer.MAX_VALUE-1,2099202,1023)==null,"VM-limit fallback");
        for(int words:new int[]{64,2049}){
            int items=(Integer.MAX_VALUE-8)/words, length=items*words;
            var table=dev.fastdfu.RecipeArena.create(length,items,words);
            check(table!=null,"near-limit directory");
            var root=rows(table);
            int stride=words<=2048?words:1024;
            int last=(length-1)/stride;
            check(root.length==1+last/GROUP && root[0]==null,"near-limit group calculation");
            dev.fastdfu.RecipeArena.mark(table,null,length-1,7);
            check(root[last/GROUP].length==1+last%GROUP && row(root,last).length<stride,"near-limit sparse tail");
            var dst=new long[words];
            check(dev.fastdfu.RecipeArena.merge(table,dst,length-words,words)==words && dst[words-1]==7,"near-limit read");
            Arrays.fill(dst,0);
            try{
                dev.fastdfu.RecipeArena.merge(table,dst,length-1,words);
                throw new AssertionError("near-limit read passed the end");
            }catch(ArrayIndexOutOfBoundsException expected){
                check(dst[0]==7 && dst[1]==0,"near-limit prefix");
            }
            for(int i=0;i<root.length-1;i++)check(root[i]==null,"near-limit eager group");
        }
    }

    private static long stat(String suffix){return dev.fastdfu.Stats.valueOf("RECIPE_"+suffix).count();}
    private static void poison(boolean write)throws Exception{
        var g=graph(4096,2048,true);
        Object key=api.key(),input=api.input(1,api.stack(7,key,false));
        g.bind(key,0);g.mark(0,0);
        Object owner=right.pages.get(g.b);
        var shadow=(long[])field(owner.getClass(),"verify").get(owner);
        check(shadow!=null && shadow[0]==1L,"missing verifier");
        shadow[0]^=4L;
        long before=stat("MISMATCH");
        var trace=basic();
        ACTIVE.set(trace);
        try{
            if(write)right.mark.invoke(g.b,1,0);
            else right.query.invoke(g.b,input,new long[64]);
            throw new AssertionError("verification failed to detect drift");
        }catch(InvocationTargetException e){
            check(e.getCause() instanceof AssertionError && stat("MISMATCH")==before+1,"mismatch signal");
        }finally{ACTIVE.remove();}
        check(trace.events.equals(write?List.of():List.of("enabled","size","slot0","empty7","key7")),"verification callbacks replayed");
    }
    private static void verify()throws Exception{
        check(stat("MISMATCH")==0 && stat("MARK_CHECK")>0 && stat("READ_CHECK")>0,"diagnostic coverage");
        poison(true);
        poison(false);
        check(stat("MISMATCH")==2,"injected errors not counted");
    }
    private static void skipFrames(){
        var p=new FettlePatch();
        var a=read(outer,ClassReader.SKIP_FRAMES);
        reject(a,()->p.outer(a),"outer without frames");
        var q=new FettlePatch();
        q.outer(read(outer,0));
        var b=read(inner,ClassReader.SKIP_FRAMES);
        reject(b,()->q.apply(b),"inner without frames");
    }
    public static void main(String[] args)throws Exception{
        if(Arrays.equals(args,new String[]{"missing"})){
            check(!FettlePatch.available(),"Fettle should be unavailable");
            System.out.println("recipe arena unavailable gate passed");
            return;
        }
        boolean verify=Arrays.equals(args,new String[]{"verify"});
        check(args.length==0 || verify,"use no arguments, missing, or verify");
        check(FettlePatch.available(),"missing or mismatched Fettle 0.1.0 pair");
        outer=resource(OUT);inner=resource(IN);
        doubles();
        skipFrames();
        for(int flags:new int[]{0,ClassReader.EXPAND_FRAMES}){
            negatives(flags);
            left=new Side(inner,false);
            right=new Side(transform(flags),true);
            grid(63,2081,false,true);
            grid(64,2047,false,false);
            grid(64,2048,true,true);
            grid(65,2016,false,false);
            grid(65,2017,true,true);
            grid(65,2018,true,false);
            grid(97,1352,true,false);
            grid(128,1024,true,false);
            grid(129,1017,true,false);
            reload();
            realBuild();
            if(flags==0){
                promotions();
                splitRows();
                nearLimit(verify);
            }
        }
        check(paged>0 && dense>0 && builds==4 && queries.get()>100 && failures.get()>0,"missing branch coverage");
        if(verify)verify();
        System.out.println("recipe arena java="+Runtime.version().feature()+" layout=rows rejects="+rejects+
                " paired_builds="+builds+" paired_queries="+queries.get()+" paired_exceptions="+failures.get()+
                " paged_checks="+paged+" dense_checks="+dense+" injected_drift="+(verify?2:0)+" unexpected=0");
    }
}

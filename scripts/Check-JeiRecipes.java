import dev.fastdfu.Stats;
import dev.fastdfu.transform.JeiRecipePatch;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.stream.Stream;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

/**
 * Load JEI's real RecipeMap and both layers of its actual index in isolated loaders.
 * Minimal stand-ins supply the API inputs. Run with JEI, FastDFU and the NeoForge
 * legacy classpath, -Dfastdfucodecs.diagnostics=true, JDK 21+. No game bootstrap.
 */
class CheckJeiRecipes extends ClassLoader {
    private static final String PREFIX = "mezz/jei/library/recipes/collect/";
    private static final String API = "mezz/jei/api/";
    private static final Map<String,String> TYPES = Map.of(
        API+"ingredients/IIngredientType", Type.getInternalName(Kind.class),
        API+"ingredients/ITypedIngredient", Type.getInternalName(Typed.class),
        API+"ingredients/IIngredientHelper", Type.getInternalName(Helper.class),
        API+"ingredients/IIngredientSupplier", Type.getInternalName(Source.class),
        API+"ingredients/subtypes/UidContext", Type.getInternalName(Context.class),
        API+"runtime/IIngredientManager", Type.getInternalName(Manager.class),
        API+"recipe/RecipeType", Type.getInternalName(Category.class),
        API+"recipe/RecipeIngredientRole", Type.getInternalName(Role.class));
    public enum Context { Recipe }
    public enum Role { IN, OUT }
    public record Category(int id) {}
    public interface Kind {}
    public interface Typed {
        Kind getType();
        default Typed cast(Kind type) { return getType().equals(type) ? this : null; }
    }
    public interface Manager { Helper getIngredientHelper(Kind type); }
    public interface Helper { Object getUid(Typed t,Context context); }
    public interface Source { List<Typed> getIngredients(Role role); }
    public record Ingredient(Kind getType, Object uid) implements Typed {}
    private static final List<Integer> trace = new ArrayList<>();
    private static int stop;
    private static final class Interrupted extends RuntimeException {}
    private static void event(int n) {
        trace.add(n);
        if (trace.size() == stop) throw new Interrupted();
    }
    // Distinct objects with equal ids, plus many intentional hash collisions.
    public record Key(int id,int serial) implements Kind {
        @Override public int hashCode() {
            event(100000 + serial);
            return (id & 3) == 0 ? -1 : Integer.rotateLeft(id, 20);
        }
        @Override public boolean equals(Object other) {
            event(200000 + serial);
            if (!(other instanceof Key k)) return false;
            event(300000 + k.serial);
            return id == k.id;
        }
    }
    private static final Manager LOGGING = type -> {
        event(400000+((Key)type).serial);
        return (t,c) -> {
            if (c!=Context.Recipe) throw new AssertionError("context");
            Object uid=((Ingredient)t).uid;
            event(500000+(uid==null ? -1 : ((Key)uid).serial));
            return uid;
        };
    };
    private static final Manager PLAIN = type -> (t,c) -> ((Ingredient)t).uid;
    private static ClassNode read(String name,int flags) throws Exception {
        var node = new ClassNode();
        new ClassReader(PREFIX+name).accept(node,flags);
        return node;
    }
    private Class<?> define(ClassNode node) {
        var writer=new ClassWriter(0);
        node.accept(new ClassRemapper(writer,new SimpleRemapper(TYPES)));
        var bytes=writer.toByteArray();
        return defineClass(null,bytes,0,bytes.length);
    }
    private static void reject(ClassNode node) {
        try {
            JeiRecipePatch.apply(node);
            throw new AssertionError("Modified map accepted");
        } catch(IllegalStateException expected) {}
    }
    private final Class<?> clazz;
    private final Method add, get, types, compact, catalyst;
    private CheckJeiRecipes(int flags,boolean patch) throws Exception {
        super(CheckJeiRecipes.class.getClassLoader());
        for(String aux:List.of("MatchBuckets","IngredientUidIndex$EntryConsumer","IngredientUidIndex",
                "IngredientToRecipesMap","RecipeIngredientTable")) define(read(aux,flags));
        var map=read("RecipeMap",flags);
        if(patch) { JeiRecipePatch.apply(map); reject(map); }
        clazz=define(map);
        add=clazz.getMethod("addRecipe",Category.class,Object.class,Source.class);
        get=clazz.getMethod("getRecipes",Category.class,Typed.class);
        types=clazz.getMethod("getRecipeTypes",Typed.class);
        catalyst=clazz.getMethod("addCatalystForCategory",Category.class,Typed.class);
        compact=clazz.getMethod("compact");
    }
    private Object map(Manager manager) throws Exception {
        Comparator<Category> order=Comparator.comparingInt(Category::id);
        return clazz.getConstructor(Comparator.class,Manager.class,Role.class).newInstance(order,manager,Role.IN);
    }
    private record Call(List<Integer> trace,boolean interrupted) {}
    private Call register(Object map,Category c,int id,List<Typed> items,int interruptAt) throws Exception {
        trace.clear();
        stop=interruptAt;
        boolean aborted=false;
        Source source=role -> {
            if (role!=Role.IN)throw new AssertionError("changed role");
            event(900000);
            return items;
        };
        try {
            add.invoke(map,c,id,source);
        } catch(InvocationTargetException cause) {
            if(!(cause.getCause() instanceof Interrupted))throw cause;
            aborted=true;
        } finally { stop=0; }
        return new Call(List.copyOf(trace),aborted);
    }
    private static void same(Object a,Object b,String what) {
        if(!Objects.equals(a,b))throw new AssertionError(what);
    }
    private static List<Typed> fixture(Random random,int count,int kinds,boolean duplicates) {
        var rows=new ArrayList<Typed>();
        for(int i=0;i<count;i++) {
            int id=duplicates?random.nextInt(131):i;
            rows.add(new Ingredient(new Key(random.nextInt(kinds),i),
                    i%29==9 ? null : new Key(id,10000+i)));
        }
        return rows;
    }
    private static void differential(int flags) throws Exception {
        var ref=new CheckJeiRecipes(flags,false);
        var opt=new CheckJeiRecipes(flags,true);
        Object left=ref.map(LOGGING), right=opt.map(LOGGING);
        Random rng=new Random(17458921);
        long startRows=Stats.JEI_RECIPE_ROWS.count(), startKeys=Stats.JEI_RECIPE_KEYS.count();
        int calls=0,checks=0,throwsChecked=0;
        var query=new Ingredient(new Key(0,100),new Key(0,101));
        ref.catalyst.invoke(left,new Category(-1),query);
        opt.catalyst.invoke(right,new Category(-1),query);
        for(int i=0;i<512;i++) {
            int n=i<108?i:i<112?512:rng.nextInt(90);
            var ingredients=fixture(rng,n,i<110?1:1+rng.nextInt(6),i>=110);
            var category=new Category(i%7);
            var a=ref.register(left,category,i,ingredients,0);
            var b=opt.register(right,category,i,ingredients,0);
            same(a,b,"hash, equality, helper or callback order at "+i);
            calls++;
            if (i%37==0) { ref.compact.invoke(left);opt.compact.invoke(right); }
        }
        ref.compact.invoke(left);opt.compact.invoke(right);
        for(int type=0;type<=6;type++)for(int value=-1;value<=512;value++) {
            var key=new Ingredient(new Key(type,901),value<0?null:new Key(value,902));
            var before=((Stream<?>)ref.types.invoke(left,key)).toList();
            var after=((Stream<?>)opt.types.invoke(right,key)).toList();
            same(before,after,"categories");
            for(int c=-1;c<=7;c++) {
                trace.clear();
                same(ref.get.invoke(left,new Category(c),key),opt.get.invoke(right,new Category(c),key),"recipe order");
                checks++;
            }
        }
        // Force exceptions in getUid, hashCode, equals, rehashing and persistent writes.
        var items=fixture(rng,64,1,false);
        var category=new Category(99);
        var normal=ref.register(ref.map(LOGGING),category,7,items,0);
        int end=normal.trace.size();
        for(int at=1;at<=end;at+=Math.max(1,end/100)) {
            Object x=ref.map(LOGGING), y=opt.map(LOGGING);
            var a=ref.register(x,category,7,items,at);
            var b=opt.register(y,category,7,items,at);
            same(a,b,"exception position "+at);
            if(!a.interrupted)throw new AssertionError("missing interruption");
            for(var key:items)same(ref.get.invoke(x,category,key),opt.get.invoke(y,category,key),"partial writes");
            throwsChecked++;
        }
        long rows=Stats.JEI_RECIPE_ROWS.count()-startRows, keys=Stats.JEI_RECIPE_KEYS.count()-startKeys;
        if(rows<1||keys<rows)throw new AssertionError("Enable diagnostics");
        System.out.println("reader_flags="+flags+" recipes="+calls+" lookup_checks="+checks+
                " interruptions="+throwsChecked+" rows="+rows+" keys="+keys+" mismatches=0");
    }

    private static void measure() throws Exception {
        var mx=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        var versions=new CheckJeiRecipes[]{new CheckJeiRecipes(0,false),new CheckJeiRecipes(0,true)};
        Kind kind=new Kind(){};
        var items=new ArrayList<Typed>();
        for(int i=0;i<4096;i++)items.add(new Ingredient(kind,new Object()));
        var workloads=new ArrayList<Source>();
        for(int n:new int[]{0,1,2,4,8,24,25,40,64,128,1024}) {
            var slice=List.copyOf(items.subList(0,n));
            workloads.add(role->slice);
        }
        var category=new Category(4);
        for(int pass=0;pass<8;pass++)for(int j=0;j<2;j++){
            int mode=(pass+j)%2;
            var v=versions[mode];
            Object map=v.map(PLAIN);
            long cpu=mx.getCurrentThreadCpuTime(), bytes=mx.getCurrentThreadAllocatedBytes(), t=System.nanoTime();
            int id=0;
            for(int i=0;i<240;i++)for(var input:workloads)v.add.invoke(map,category,id++,input);
            long total=System.nanoTime()-t;
            long used=mx.getCurrentThreadAllocatedBytes()-bytes, active=mx.getCurrentThreadCpuTime()-cpu;
            if(((List<?>)v.get.invoke(map,category,items.get(1023))).size()!=240)throw new AssertionError();
            System.out.println("pass="+pass+" patched="+(mode==1)+" wall_us="+total/1000+
                    " cpu_us="+active/1000+" bytes="+used);
        }
    }

    public static void main(String[] args) throws Exception {
        if(!JeiRecipePatch.available())throw new AssertionError("JEI or fastutil mismatch");
        if(args.length>0&&args[0].equals("measure")){measure();return;}
        var changed=read("RecipeMap",0);
        changed.methods.stream().filter(m->m.name.equals("addRecipe")).findFirst().orElseThrow()
                .instructions.insert(new InsnNode(Opcodes.NOP));
        reject(changed);
        differential(0);
        differential(ClassReader.EXPAND_FRAMES);
        System.out.println("modified_rejected=true duplicate_rejected=true");
    }
}

import dev.fastdfu.Stats;
import dev.fastdfu.ModelVariants;
import dev.fastdfu.transform.ModelPatch;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

/**
 * Run with JDK 21, -Dfastdfucodecs.diagnostics=true, the 1.21.1 NeoForge legacy classpath,
 * ModernFix and the release mod. Load ModernFix's real builder twice in separate loaders.
 * Substitute the few game classes it calls so this test never initializes a game registry.
 */
class CheckModelVariants extends ClassLoader {
    private static final String OWNER = "org/embeddedt/modernfix/neoforge/dynresources/ModelLocationBuilder";
    private static final Map<String,String> TYPES = Map.of(
        "net/minecraft/world/level/block/Block", Type.getInternalName(Block.class),
        "net/minecraft/world/level/block/state/BlockState", Type.getInternalName(State.class),
        "net/minecraft/world/level/block/state/properties/Property", Type.getInternalName(Property.class),
        "net/minecraft/resources/ResourceLocation", Type.getInternalName(Id.class),
        "net/minecraft/client/resources/model/ModelResourceLocation", Type.getInternalName(Model.class));
    private final Object builder;
    private final Method generate;
    private int calls, variants;
    private static final class Interrupt extends RuntimeException {}
    public record Id(int index) {}
    public record Model(Id id, String variant) {}
    public record State(Map<Property,String> getValues) {}
    public record Block(State defaultBlockState) {}
    public record Property(String name, List<String> values) {
        public String getName() { return name; }
        public String getName(Comparable<?> value) { return (String)value; }
        public Collection<String> getPossibleValues() { return values; }
    }
    private static ClassNode read(String owner,int flags) throws Exception {
        var node = new ClassNode();
        new ClassReader(owner).accept(node,flags);
        return node;
    }
    private Class<?> define(ClassNode node) {
        var out = new ClassWriter(0);
        node.accept(new ClassRemapper(out,new SimpleRemapper(TYPES)));
        byte[] bytes = out.toByteArray();
        return defineClass(null,bytes,0,bytes.length);
    }
    private static void reject(ClassNode node) {
        try {
            ModelPatch.apply(node);
            throw new AssertionError("Accepted changed model builder");
        } catch (IllegalStateException expected) {}
    }
    CheckModelVariants(boolean patch, int flags) throws Exception {
        super(CheckModelVariants.class.getClassLoader());
        var main = read(OWNER,flags);
        if (patch) {
            ModelPatch.apply(main);
            reject(main);
        }
        define(read(OWNER+"$PropertyData",flags));
        Class<?> type = define(main);
        builder = type.getConstructor().newInstance();
        generate = type.getMethod("generateForBlock",Set.class,Block.class,Id.class);
    }

    // Compare every add, using a collection able to reject duplicates and throw at a given position.
    private List<Model> emit(Block block, Id id, int stop) throws Exception {
        var log = new ArrayList<Model>();
        var out = new LinkedHashSet<Model>() {
            @Override public boolean add(Model m) {
                if (m.id() != id) throw new AssertionError("Wrong model ID");
                log.add(m);
                if (log.size() == stop) throw new Interrupt();
                return super.add(m);
            }
        };
        try {
            generate.invoke(builder,out,block,id);
            if (stop > 0) throw new AssertionError("Expected Set.add to fail");
        } catch (InvocationTargetException wrapped) {
            if (!(wrapped.getCause() instanceof Interrupt) || log.size()!=stop) throw wrapped;
        }
        calls++;
        variants += log.size();
        return log;
    }
    private static void compare(CheckModelVariants a,CheckModelVariants b,int id,int stop,Property... axes) throws Exception {
        var values = new LinkedHashMap<Property,String>();
        for (var axis:axes) values.put(axis,"unused");
        var block = new Block(new State(values));
        var key = new Id(id);
        var before = a.emit(block,key,stop);
        var after = b.emit(block,key,stop);
        if (!before.equals(after)) throw new AssertionError("Changed variants or order for "+id);
        // Each operation must construct a fresh key, including repeated rows with identical values.
        var unique = Collections.newSetFromMap(new IdentityHashMap<Model,Boolean>());
        unique.addAll(after);
        if (unique.size()!=after.size()) throw new AssertionError("Reused key object");
    }
    private static Property prop(String name,String... values) { return new Property(name,List.of(values)); }
    private static void run(int flags) throws Exception {
        var a = new CheckModelVariants(false,flags);
        var b = new CheckModelVariants(true,flags);
        long built = Stats.MODEL_BUILD.count(), reused = Stats.MODEL_REUSE.count();
        var x = prop("facing","NORTH","South","East","West");
        var y = prop("open","False","TRUE");
        var z = prop("LEVEL","A","a","x","\u0130");
        compare(a,b,1,3,x,y);
        compare(a,b,2,0,x,y);
        compare(a,b,2,0,x,y);
        if (Stats.MODEL_BUILD.count()-built!=8 || Stats.MODEL_REUSE.count()-reused!=11)
            throw new AssertionError("Wrong warmup counts or diagnostics disabled");
        compare(a,b,3,0,y,x);
        compare(a,b,4,0,x,y,z);
        compare(a,b,5,0,prop("open","TRUE","False"),x);
        compare(a,b,6,0,prop("open","False","TRUE","Unknown"),x);
        compare(a,b,7,0,prop("empty"));
        compare(a,b,8,0);
        compare(a,b,9,0);
        compare(a,b,10,0,z,z);
        compare(a,b,11,0,prop("level","a","a","x","i\u0307"));
        var random = new Random(907711);
        var pool = new Property[]{x,y,z,prop("b","1","2","4"),prop("c","a","b","c"),prop("d","x","y")};
        for (int i=0;i<1000;i++) {
            Collections.shuffle(Arrays.asList(pool),random);
            compare(a,b,i,0,Arrays.copyOf(pool,random.nextInt(pool.length+1)));
        }
        // Oversized Cartesian products fall back to ordinary rendering.
        Property[] large = new Property[15];
        for(int i=0;i<large.length;i++) large[i]=prop("l"+i,"0","1");
        long last=Stats.MODEL_REUSE.count();
        for(int i=0;i<2;i++) compare(a,b,30+i,0,large);
        if (Stats.MODEL_REUSE.count()!=last) throw new AssertionError("Cached oversized product");
        // Force the schema limit, then revisit the earliest cached schema and a new one.
        for(int i=0;i<2050;i++) compare(a,b,40+i,0,prop("axis"+i,"a"));
        last=Stats.MODEL_REUSE.count();
        compare(a,b,1,0,x,y);
        compare(a,b,2,0,prop("axis2049","a"));
        if (Stats.MODEL_REUSE.count()-last!=8) throw new AssertionError("Schema budget failure");
        if (Stats.MODEL_BUILD.count()-built+Stats.MODEL_REUSE.count()-reused!=b.variants)
            throw new AssertionError("Counter mismatch");
        System.out.println("reader_flags="+flags+" calls="+b.calls+" variants="+b.variants+
                " built="+(Stats.MODEL_BUILD.count()-built)+" reused="+(Stats.MODEL_REUSE.count()-reused)+" mismatches=0");
    }
    private static void budgets() {
        var builder = new StringBuilder();
        var chars = new ModelVariants();
        long initial = Stats.MODEL_REUSE.count();
        var label = "v".repeat(1024);
        var products = Collections.nCopies(16384,List.of(label));
        var axes = List.of(Collections.nCopies(16384,label));
        var rows = chars.rows(products,axes,builder);
        for (int i=0;i<rows.size();i++) if (!rows.get(i).equals(label)) throw new AssertionError("Wrong row");
        var repeat = chars.rows(products,axes,builder);
        if (!repeat.get(16383).equals(label)) throw new AssertionError("Last cached row");
        var small = List.of(List.of("a"));
        for (int i=0;i<2;i++) if (!chars.rows(small,small,builder).get(0).equals("a"))
            throw new AssertionError("Uncached row");
        if (Stats.MODEL_REUSE.count()!=initial+1) throw new AssertionError("Character limit");

        var slots = new ModelVariants();
        initial = Stats.MODEL_REUSE.count();
        for (int i=0;i<17;i++) {
            String value="axis="+i;
            var values=Collections.nCopies(16384,List.of(value));
            var axis=List.of(Collections.nCopies(16384,value));
            for (int pass=0;pass<2;pass++) if (!slots.rows(values,axis,builder).get(0).equals(value))
                throw new AssertionError("Slot contents");
        }
        if (Stats.MODEL_REUSE.count()!=initial+16) throw new AssertionError("Slot limit");
        System.out.println("characters=16777216 slots=262144 boundaries=ok");
    }
    public static void main(String[] args) throws Exception {
        if (!ModelPatch.available()) throw new AssertionError("Expected pinned ModernFix");
        var changed = read(OWNER,0);
        changed.methods.stream().filter(m -> m.name.equals("generateForBlock")).findFirst().orElseThrow()
                .instructions.insert(new InsnNode(Opcodes.NOP));
        reject(changed);
        run(0);
        run(ClassReader.EXPAND_FRAMES);
        budgets();
        System.out.println("modified_rejected=true duplicate_rejected=true");
    }
}

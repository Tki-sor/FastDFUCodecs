import dev.fastdfu.JeiFilterStrings;
import dev.fastdfu.Stats;
import dev.fastdfu.transform.JeiFilterPatch;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import net.mezzdev.config.api.sorting.ISortingConfig;
import net.mezzdev.config.api.value.serializer.IConfigValueSerializer;
import net.mezzdev.config.api.value.serializer.IDeserializeResult;
import net.mezzdev.config.serializers.StringSerializer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/**
 * Java 21+, the production jar, ASM, extracted MezzConfig jar and game legacy classpath.
 * Run with diagnostics enabled. Argument 0 is a read-only JEI recipe-category-sort-order.ini.
 * Only throw-away fixtures use disk writes. No Minecraft registry is initialized.
 */
class CheckJeiFilter {
    private static final String OWNER = "net.mezzdev.config.sorting.SortingConfig";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_.:+/\\-]+");
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static ClassNode read(int flags) throws IOException {
        var node = new ClassNode();
        new ClassReader(OWNER).accept(node, flags);
        return node;
    }
    private static void reject(ClassNode node) {
        try {
            JeiFilterPatch.apply(node);
            throw new AssertionError("Accepted modified sorter");
        } catch (IllegalStateException ok) {}
    }
    private static byte[] write(boolean patch, int flags) throws IOException {
        var node = read(flags);
        if (patch) {
            JeiFilterPatch.apply(node);
            reject(node);
        }
        var out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }

    // The nested classes must share the same nest host in each loader. Keep APIs and
    // serializers in the parent so the tests can use typed calls to both implementations.
    private static final class Loader extends ClassLoader {
        final byte[] owner;
        Loader(boolean patch, int flags) throws IOException {
            super(CheckJeiFilter.class.getClassLoader());
            owner = write(patch,flags);
        }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("net.mezzdev.config.sorting.")) return super.loadClass(name,resolve);
            synchronized (getClassLoadingLock(name)) {
                var klass = findLoadedClass(name);
                if (klass == null) {
                    try (var in = getResourceAsStream(name.replace('.','/') + ".class")) {
                        byte[] code = name.equals(OWNER) ? owner : Objects.requireNonNull(in).readAllBytes();
                        klass = defineClass(name,code,0,code.length);
                    } catch (IOException e) { throw new ClassNotFoundException(name,e); }
                }
                if (resolve) resolveClass(klass);
                return klass;
            }
        }
    }
    private static final class Side {
        final Class<?> owner;
        final Method identity;
        final ISortingConfig<String> strings;
        Side(boolean patch,int flags) throws Exception {
            owner = new Loader(patch,flags).loadClass(OWNER);
            identity = owner.getDeclaredMethod("getSerializedIdentity",Object.class);
            identity.setAccessible(true);
            strings = config(null, StringSerializer.INSTANCE, Comparator.naturalOrder());
        }
        @SuppressWarnings("unchecked")
        ISortingConfig<String> config(Path path, IConfigValueSerializer<String> serializer, Comparator<String> order) throws Exception {
            if (path == null)
                return (ISortingConfig<String>)owner.getMethod("inMemory",IConfigValueSerializer.class,
                        Comparator.class,boolean.class).invoke(null,serializer,order,true);
            return (ISortingConfig<String>)owner.getConstructor(Path.class,IConfigValueSerializer.class,
                    Comparator.class,boolean.class).newInstance(path,serializer,order,true);
        }
        Result call(ISortingConfig<String> target, Object value) throws Exception {
            try {
                Object answer=identity.invoke(target,value);
                return new Result((String)answer,answer==value,"");
            } catch (InvocationTargetException failure) {
                StringBuilder path = new StringBuilder();
                for (Throwable cause=failure.getCause(); cause!=null; cause=cause.getCause())
                    path.append(cause.getClass().getName()).append('/').append(cause.getMessage()).append('\n');
                return new Result(null,false,path.toString());
            }
        }
        String validate(ISortingConfig<String> target,List<?> groups) throws Exception {
            var method=owner.getDeclaredMethod("validateSerializedIdentities",List.class);
            method.setAccessible(true);
            try {
                method.invoke(target,groups);
                return "";
            } catch (InvocationTargetException failure) {
                StringBuilder errors=new StringBuilder();
                for(Throwable cause=failure.getCause();cause!=null;cause=cause.getCause())
                    errors.append(cause.getClass().getName()).append('/').append(cause.getMessage()).append('\n');
                return errors.toString();
            }
        }
    }
    private record Result(String value, boolean sameObject, String failure) {}
    private static final class Stateful implements IConfigValueSerializer<String> {
        final StringBuilder calls=new StringBuilder();
        final int kind;
        Stateful(int kind){this.kind=kind;}
        public boolean isValid(String value) {calls.append("v");return kind!=1;}
        public String serialize(String value) {
            calls.append("s");
            return switch (kind) {
                case 2 -> null;
                case 3 -> throw new IllegalArgumentException("deliberate");
                case 4 -> value+calls.length();
                default -> value;
            };
        }
        public IDeserializeResult<String> deserialize(String value) {
            calls.append("d");
            return switch (kind) {
                case 5 -> IDeserializeResult.failure("deliberate");
                case 6 -> IDeserializeResult.success(value+"x");
                default -> IDeserializeResult.success(value);
            };
        }
        public String getValidValuesDescription(){return "test";}
    }
    private static void compareCallbacks(Side a,Side b) throws Exception {
        long start=Stats.JEI_STRING_FAST.count();
        for (int k=0;k<=6;k++) {
            var left=new Stateful(k);var right=new Stateful(k);
            var x=a.call(a.config(null,left,Comparator.naturalOrder()),"minecraft:crafting");
            var y=b.call(b.config(null,right,Comparator.naturalOrder()),"minecraft:crafting");
            require(x.equals(y)&&x.failure.isEmpty()==(k==0),"Custom serializer behavior "+k);
            var keys=List.of(List.of("a:b","BB","Aa","a:b"));
            require(a.validate(a.config(null,left,Comparator.naturalOrder()),keys)
                    .equals(b.validate(b.config(null,right,Comparator.naturalOrder()),keys)),"Group callbacks "+k);
            require(!left.calls.isEmpty() && left.calls.toString().equals(right.calls.toString()),"Callback order "+k);
        }
        require(Stats.JEI_STRING_FAST.count()==start,"Took shortcut for custom serializer");
    }
    private static final class OnlyIterator extends ArrayList<String> {
        int traversals;
        OnlyIterator(){super(List.of("Aa","BB","string:plain"));}
        @Override public int size(){throw new AssertionError("Unexpected size callback");}
        @Override public String get(int index){throw new AssertionError("Unexpected get callback");}
        @Override public Iterator<String> iterator(){traversals++;return List.of("Aa","BB","string:plain").iterator();}
    }
    private static void groups(Side a,Side b)throws Exception{
        boolean enabled=Boolean.parseBoolean(System.getProperty("fastdfucodecs.jeiGroups","true"));
        var keys=List.of("Aa","BB","Aa","a:b",new String("a:b"),"X_+.:/-");
        require(keys.get(0).hashCode()==keys.get(1).hashCode(),"Expected a hash collision");
        var cases=List.<List<?>>of(List.of(keys),List.of(new ArrayList<>(keys)),List.of(keys,keys,List.of()),
                List.of(List.of(),keys,List.of("X"),keys),List.of(keys,List.of(),List.of("x y")),List.of(List.of("")),
                List.of(List.of("a",1)),List.of(Arrays.asList("a",null)),List.of(Collections.unmodifiableList(keys)),
                List.of(keys,keys,new ArrayList<>(keys)),List.of(keys,keys,List.of("trailing ")),List.of(List.of("中:文")));
        for(int i=0;i<cases.size();i++){
            var c=cases.get(i);
            long before=Stats.JEI_GROUPS.count();
            require(a.validate(a.strings,c).equals(b.validate(b.strings,c)),"Group result "+i);
            require(Stats.JEI_GROUPS.count()==before+((enabled && i<4)?1:0),"Group gate "+i);
        }
        long before=Stats.JEI_GROUPS.count();
        var custom=new OnlyIterator();
        require(a.validate(a.strings,List.of(custom)).equals(b.validate(b.strings,List.of(custom))),"Custom iterator result");
        require(custom.traversals==2 && Stats.JEI_GROUPS.count()==before,"Replayed custom iterator");
        String x=new String("a:x"),y=new String("a:x");
        var beforeSort=a.config(null,StringSerializer.INSTANCE,Comparator.naturalOrder());
        var afterSort=b.config(null,StringSerializer.INSTANCE,Comparator.naturalOrder());
        for(var value:List.of(x,y,x)){
            var reference=beforeSort.getSortedValues(List.of(value)).getFirst();
            var actual=afterSort.getSortedValues(List.of(value)).getFirst();
            require(actual==reference,"Changed string identity");
        }
        System.out.println("group_cases="+(cases.size()+1)+" enabled="+enabled+" identity=true callbacks=true");
    }
    private static List<Object> exercise(Side side,Path file) throws Exception {
        var report = new ArrayList<Object>();
        Comparator<String> order=(a,b)->{report.add("compare "+a+" "+b);return a.compareTo(b);};
        var config=side.config(file,StringSerializer.INSTANCE,order);
        Runnable remove=config.addChangeListener(()->report.add("changed"));
        var names=List.of("a:x","中:文","a:b","a:x","a+1:extra","1","\"quoted","x y","#value","[1]");
        var unique=new ArrayList<>(new LinkedHashSet<>(names));
        report.add(config.getSortedValues(names));
        report.add(config.getDefaultSortedValues(names));
        var hidden=List.of("a:x","中:文","1");
        report.add(config.setSortedValues(names,hidden));
        for(String key:unique) {
            boolean visible=config.isVisible(names.stream().map(String::new).toList(),new String(key));
            require(visible==hidden.contains(key),"Visibility did not follow sorting config");
            report.add(visible);
        }
        report.add(config.isVisible(names,"absent"));
        Collections.reverse(unique);
        report.add(config.setSortedValues(names,unique));
        remove.run();
        report.add(config.setSortedValues(names,hidden));
        report.add(config.getSortedValues(names));
        var text=Files.readString(file);
        require(text.contains("a:x") && text.contains("中:文") && report.contains("changed"),"No persisted visibility update");
        report.add(text);
        var loaded=side.config(file,StringSerializer.INSTANCE,order);
        report.add(loaded.getSortedValues(names));
        report.add(loaded.isVisible(names,"a:x"));
        report.add(loaded.isVisible(names,"x y"));
        return report;
    }
    private static void exerciseBoth(Side a,Side b) throws Exception {
        Path dir=Files.createTempDirectory("fastdfu-mezz-");
        Path left=dir.resolve("a.ini"),right=dir.resolve("b.ini");
        try {
            require(exercise(a,left).equals(exercise(b,right)),"Order, visibility or file contents");
        } finally {
            Files.deleteIfExists(left);Files.deleteIfExists(right);Files.deleteIfExists(dir);
        }
    }
    private static void check(Side a,Side b,int flags,List<String> keys) throws Exception {
        groups(a,b);
        var values=new ArrayList<Object>(keys);
        values.addAll(Arrays.asList(null,1,""," ","\u0000","s\tX","aa\n","..","true","false","-9","+","null",
                "////","CON","+_.-/:","\"a\"","[1]","\\","x y","Foo:Bar","mod:工具/铁","😀","\ud801","\udc00",
                "\udc01\ud800","a".repeat(1024),"q".repeat(200)+"\u2000"));
        var random=new Random(112076);
        for(int i=0;i<1600;i++){
            var text=new StringBuilder();
            for(int j=random.nextInt(1,70);j>0;j--)
                text.append((char)random.nextInt(i%3==0?65536:128));
            values.add(text.toString());
        }
        int fast=0,failures=0;
        long start=Stats.JEI_STRING_FAST.count();
        for (var value:values) {
            var old=a.call(a.strings,value);
            var changed=b.call(b.strings,value);
            require(old.equals(changed),"Scalar result differed");
            if(!old.failure.isEmpty())failures++;
            if (value instanceof String s && SAFE.matcher(s).matches()) {
                require(old.sameObject && old.failure.isEmpty(),"Unexpected non-identity for plain scalar");
                fast++;
            }
        }
        require(Stats.JEI_STRING_FAST.count()-start==fast,"Wrong coverage or missing diagnostics");
        require(failures>2 && fast>=keys.size(),"Insufficient differential coverage");
        compareCallbacks(a,b);
        exerciseBoth(a,b);
        System.out.println("reader_flags="+flags+" scalars="+values.size()+" expected_failures="+failures+
                " direct="+fast+" custom_serializers=7 visibility=true order=true listeners=true files=true mismatches=0");
    }
    private static long replay(Side side,List<String> keys,int visits) {
        long matches=0;
        for(int i=0;i<visits;i++) {
            // RecipeCategorySortingConfig sends a fresh String for each UID on each query.
            var names=keys.stream().map(String::new).toList();
            if (side.strings.isVisible(names,new String(keys.get(i%keys.size()))))matches++;
        }
        return matches;
    }
    private static void measure(Side a,Side b,List<String> keys) {
        var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemoryEnabled())return;
        int visits=32;
        for(var side:List.of(a,b))require(replay(side,keys,12)==12,"Warmup");
        for(int trial=0;trial<4;trial++) {
            for(var side:trial%2==0?List.of(a,b):List.of(b,a)) {
                long count=Stats.JEI_STRING_FAST.count();
                long groups=Stats.JEI_GROUPS.count();
                long alloc=bean.getCurrentThreadAllocatedBytes();
                long start=System.nanoTime();
                long matches=replay(side,keys,visits);
                long elapsed=System.nanoTime()-start;
                long bytes=bean.getCurrentThreadAllocatedBytes()-alloc;
                long direct=Stats.JEI_STRING_FAST.count()-count;
                long batches=Stats.JEI_GROUPS.count()-groups;
                require(matches==visits && ((side==b)==(direct>0)),"Replay mismatch");
                require((side==b && dev.fastdfu.Options.JEI_GROUPS)==(batches>0),"Missing groups");
                System.out.println("trial="+(trial+1)+" patched="+(side==b)+" categories="+keys.size()+
                        " queries="+visits+" direct="+direct+" groups="+batches+" bytes="+bytes+" wall_us="+elapsed/1000);
            }
        }
    }
    public static void main(String[] args)throws Exception{
        require(JeiFilterPatch.available(),"Expected pinned MezzConfig");
        for(int i=0;i<=Character.MAX_VALUE;i++){
            String name="z:"+(char)i+"/test";
            require(JeiFilterStrings.unquoted(name)==SAFE.matcher(name).matches(),"Alphabet mismatch");
        }
        var changed=read(0);
        changed.methods.stream().filter(m->m.name.equals("getSerializedIdentity")).findFirst().orElseThrow()
                .instructions.insert(new InsnNode(Opcodes.NOP));
        reject(changed);
        var groupBody=read(0);
        groupBody.methods.stream().filter(m->m.name.equals("validateSerializedIdentities")
                && m.desc.equals("(Ljava/util/List;)V")).findFirst().orElseThrow().instructions.insert(new InsnNode(Opcodes.NOP));
        reject(groupBody);
        var field=read(0);
        field.fields.stream().filter(f->f.name.equals("serializer")).findFirst().orElseThrow().access=Opcodes.ACC_PUBLIC;
        reject(field);
        var keys=Files.readAllLines(Path.of(args[0])).stream().filter(s->s.startsWith("\\="))
                .map(s->s.substring(2)).filter(s->SAFE.matcher(s).matches()).toList();
        require(!keys.isEmpty(),"Missing plain category names");
        System.out.println("all_chars=65536 modified_rejected=true field_rejected=true duplicate_rejected=true");
        var a=new Side(false,0);var b=new Side(true,0);
        check(a,b,0,keys);
        check(new Side(false,ClassReader.EXPAND_FRAMES),new Side(true,ClassReader.EXPAND_FRAMES),ClassReader.EXPAND_FRAMES,keys);
        measure(a,b,keys);
    }
}

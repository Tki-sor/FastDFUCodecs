import java.io.*;
import java.nio.file.*;
import java.nio.file.spi.FileSystemProvider;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import com.google.common.base.Joiner;
import dev.fastdfu.*;
import dev.fastdfu.transform.PackPathPatch;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Offline check. Supply both 21.1.259 client SRG and 21.1.238 merged JARs. */
final class CheckPackPaths {
    static final String CLASS = "net/minecraft/server/packs/PathPackResources";
    static final String SITE = "lambda$listPath$5";
    static final Joiner SLASH = Joiner.on("/");
    static int checks, rejected, paths;
    static void require(boolean ok) {
        if (!ok) throw new AssertionError("check " + checks);
        checks++;
    }
    static ClassNode read(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node,0);
        return node;
    }
    static byte[] bytes(ClassNode node) {
        var out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }
    static MethodNode method(ClassNode node,String name) {
        return node.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }
    static AbstractInsnNode code(ClassNode n,String name,int index) {
        return Arrays.stream(method(n,name).instructions.toArray()).filter(x->x.getOpcode()>=0).skip(index).findFirst().orElseThrow();
    }
    static void reject(byte[] data, Consumer<ClassNode> change) {
        var node=read(data);
        change.accept(node);
        var before=bytes(node);
        try {
            PackPathPatch.apply(node);
            throw new AssertionError("Unexpected rewrite " + rejected);
        } catch (IllegalStateException ok) {
            require(Arrays.equals(before,bytes(node)));
            rejected++;
        }
    }
    static void target(String file) throws IOException {
        byte[] data;
        try(var jar=new JarFile(file);var in=jar.getInputStream(jar.getJarEntry(CLASS+".class"))) {
            data=in.readAllBytes();
        }
        var node=read(data);
        byte[] before=bytes(node);
        var call=code(node,SITE,4);
        PackPathPatch.apply(node);
        var newCall=(MethodInsnNode)code(node,SITE,4);
        require(newCall.getOpcode()==INVOKESTATIC && newCall.owner.equals("dev/fastdfu/PackPaths")
                && newCall.name.equals("join") && !newCall.itf
                && newCall.desc.equals("(Lcom/google/common/base/Joiner;Ljava/lang/Iterable;)Ljava/lang/String;"));
        try {
            PackPathPatch.apply(node);
            throw new AssertionError("second rewrite");
        } catch(IllegalStateException ok) { require(code(node,SITE,4)==newCall); }
        method(node,SITE).instructions.set(newCall,call);
        require(Arrays.equals(before,bytes(node)));
        // An unrelated wrapper on the class is allowed. Never touch its body.
        node.methods.add(new MethodNode(ACC_PRIVATE|ACC_STATIC,"unrelated","()V",null,null));
        var other=method(node,"unrelated");
        other.instructions.add(new InsnNode(RETURN));
        var unchanged=bytes(node);
        var old=code(node,SITE,4);
        PackPathPatch.apply(node);
        method(node,SITE).instructions.set(code(node,SITE,4),old);
        require(Arrays.equals(unchanged,bytes(node)));
        reject(data,n->n.name+="$other");
        reject(data,n->method(n,SITE).access|=ACC_SYNCHRONIZED);
        reject(data,n->method(n,SITE).desc="()V");
        reject(data,n->method(n,SITE).name+="other");
        reject(data,n->method(n,"listPath").access|=ACC_SYNCHRONIZED);
        reject(data,n->method(n,"<clinit>").access|=ACC_SYNCHRONIZED);
        reject(data,n->n.fields.stream().filter(f->f.name.equals("PATH_JOINER")).findFirst().orElseThrow().access &= ~ACC_FINAL);
        reject(data,n->((LdcInsnNode)code(n,"<clinit>",2)).cst="\\");
        reject(data,n->((MethodInsnNode)code(n,"<clinit>",3)).name="other");
        reject(data,n->((FieldInsnNode)code(n,"<clinit>",4)).owner="other");
        reject(data,n->((FieldInsnNode)code(n,SITE,0)).desc="Ljava/lang/Object;");
        reject(data,n->((VarInsnNode)code(n,SITE,1)).var=3);
        reject(data,n->((VarInsnNode)code(n,SITE,2)).var=0);
        for(int index:new int[]{3,4,8}) {
            reject(data,n->((MethodInsnNode)code(n,SITE,index)).name+="2");
            reject(data,n->((MethodInsnNode)code(n,SITE,index)).desc="(Ljava/lang/Object;)Ljava/lang/String;");
            reject(data,n->((MethodInsnNode)code(n,SITE,index)).itf=!((MethodInsnNode)code(n,SITE,index)).itf);
            reject(data,n->((MethodInsnNode)code(n,SITE,index)).owner="other");
        }
        reject(data,n->((VarInsnNode)code(n,SITE,5)).var=3);
        reject(data,n->((VarInsnNode)code(n,SITE,6)).var=2);
        reject(data,n->((VarInsnNode)code(n,SITE,7)).var=3);
        reject(data,n->method(n,SITE).instructions.insert(new InsnNode(NOP)));
        reject(data,n->method(n,"close").instructions.insert(new FieldInsnNode(GETSTATIC,CLASS,"PATH_JOINER","Lcom/google/common/base/Joiner;")));
        reject(data,n->method(n,"close").instructions.insert(new FieldInsnNode(PUTSTATIC,CLASS,"PATH_JOINER","Lcom/google/common/base/Joiner;")));
        reject(data,n->{
            for(var x:method(n,"listPath").instructions)
                if (x instanceof InvokeDynamicInsnNode i && i.name.equals("accept")) i.name="alias";
        });
        reject(data,n->{
            for(var x:method(n,"listPath").instructions)
                if (x instanceof InvokeDynamicInsnNode i && i.name.equals("accept")) i.bsmArgs[1]=i.bsm;
        });
    }
    static void compare(Joiner joiner, Iterable<?> value, boolean eligible) {
        long hits=Stats.PACK_PATH.count(), neg=Stats.PACK_PATH_FALLBACK.count();
        String expected=joiner.join(value), actual=PackPaths.join(joiner,value);
        require(actual.equals(expected));
        if (Options.DIAGNOSTICS) {
            int fast=eligible&&Options.PACK_PATHS?1:0;
            require(Stats.PACK_PATH.count()==hits+fast);
            require(Stats.PACK_PATH_FALLBACK.count()==neg+1-fast);
        }
        paths++;
    }
    static void checkVolume(Path a,Path b)throws Exception {
        var provider=FileSystemProvider.installedProviders().stream()
                .filter(p->p.getClass().getName().equals("cpw.mods.niofs.union.UnionFileSystemProvider")).findFirst().orElseThrow();
        try (var fs=provider.newFileSystem(a,Map.of("additional",List.of(b)))) {
            var origin=fs.getPath("assets","data");
            compare(Joiner.on(":"),origin,false);
            compare(SLASH.skipNulls(),origin,false);
            compare(SLASH,origin,true);
            compare(SLASH,origin.toAbsolutePath(),false);
            compare(SLASH,origin.relativize(origin),true);
            for (var key:List.of("a","..",".","abc//def","a\\b","x///","普通","🧭","~+/x",".hidden"," ","ᴘ/测试/π")) {
                var file=fs.getPath(key);
                compare(SLASH,file,!file.isAbsolute());
                compare(SLASH,origin.relativize(file),true);
                compare(SLASH,origin.toAbsolutePath().relativize(file.toAbsolutePath()),true);
            }
            String[] words={"a","z","assets","recipes","foo.json","a.b","a_b","内层","3",".","..","s1234567","📦"};
            var rnd=new Random(872356L);
            for(int i=0;i<20000;i++){
                var parts=new String[1+rnd.nextInt(12)];
                for(int j=0;j<parts.length;j++)parts[j]=words[rnd.nextInt(words.length)];
                var p=fs.getPath(i%3==0?"assets":"other",parts);
                compare(SLASH,(i%2==0?origin:fs.getPath("assets")).relativize(p),true);
            }
            compare(Joiner.on("x"),origin,false);
        }
    }
    public static void main(String[] args)throws Exception {
        if (args.length!=2)throw new IllegalArgumentException("SRG and merged game JARs required");
        for(var data:args)target(data);
        compare(SLASH,Path.of("x","y"),false);
        compare(SLASH,List.of("x","y"),false);
        compare(SLASH,List.of(),false);
        compare(SLASH.useForNull("none"),Arrays.asList("x",null,"z"),false);
        try{PackPaths.join(SLASH,null);throw new AssertionError();}catch(NullPointerException ok){}
        try{PackPaths.join(null,List.of());throw new AssertionError();}catch(NullPointerException ok){}
        int[] calls={0};
        Iterable<String> counted=()->{calls[0]++;return List.of("a","b").iterator();};
        require("a/b".equals(PackPaths.join(SLASH,counted)) && calls[0]==1);
        Path root=Files.createTempDirectory("fastdfu-paths-");
        Path a=Files.createDirectory(root.resolve("main")), b=Files.createDirectory(root.resolve("second"));
        try{checkVolume(a,b);}finally{Files.delete(a);Files.delete(b);Files.delete(root);}
        require(Stats.PACK_PATH_MISMATCH.count()==0);
        require(Stats.PACK_PATH_CHECK.count()==(Options.VERIFY_PACK_PATHS?Stats.PACK_PATH.count():0));
        System.out.printf(Locale.ROOT,"jdk=%d enabled=%b verify=%b targets=2 rejected=%d checks=%d paths=%d hit=%d comparison=%d mismatches=%d%n",
                Runtime.version().feature(),Options.PACK_PATHS,Options.VERIFY_PACK_PATHS,rejected,checks,paths,
                Stats.PACK_PATH.count(),Stats.PACK_PATH_CHECK.count(),Stats.PACK_PATH_MISMATCH.count());
    }
}

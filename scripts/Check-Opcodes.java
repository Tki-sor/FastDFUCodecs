import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.spongepowered.asm.util.Bytecode;

/** Compare both public overloads with Mixin's own original, private lookup in a fresh JVM. */
class CheckOpcodes {
    static final Method original;
    static {
        try{
            original=Bytecode.class.getDeclaredMethod("getOpcodeName",int.class,String.class,int.class);
            original.setAccessible(true);
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    static void check(boolean passed){if(!passed)throw new AssertionError("Inconsistent opcode name");}
    static String expected(int code)throws Exception{return (String)original.invoke(null,code,"UNINITIALIZED_THIS",1);}

    static boolean hasCache(Class<?> type){
        return Arrays.stream(type.getDeclaredFields()).anyMatch(x->x.getName().equals("fastdfu$opcodeNames"));
    }
    static byte[] bytes(Class<?> type)throws IOException{
        try(var in=type.getResourceAsStream(type.getSimpleName()+".class")){
            if(in==null)throw new IOException("Missing class bytes for "+type.getName());
            return in.readAllBytes();
        }
    }

    // Defining Bytecode here exercises the installed transformer itself.
    static final class ProbeLoader extends ClassLoader {
        private final boolean hideResource;
        ProbeLoader(boolean hideResource){
            super(Bytecode.class.getClassLoader());
            this.hideResource=hideResource;
        }
        @Override public URL getResource(String name){
            return hideResource && name.equals("org/objectweb/asm/Opcodes.class") ? null : super.getResource(name);
        }
        Class<?> define(Class<?> type,byte[] raw){
            return defineClass(type.getName(),raw,0,raw.length);
        }
        void probe(byte[] raw,boolean active)throws Exception{
            var copy=define(Bytecode.class,raw);
            check(hasCache(copy)==active);
            check(expected(21).equals(copy.getMethod("getOpcodeName",int.class).invoke(null,21)));
        }
    }

    static AbstractInsnNode[] replay(boolean active)throws Exception{
        byte[] raw=bytes(Bytecode.class);
        var reader=new ClassReader(raw);
        var node=new ClassNode();
        reader.accept(node,0);
        var stream=new ArrayList<AbstractInsnNode>();
        // Mixin visits labels, frames and line nodes as well as actual instructions.
        for(var method:node.methods)for(var insn:method.instructions)stream.add(insn);
        check(!stream.isEmpty());

        // Like MC-BOOTSTRAP, delegate ASM classes without exposing their resources.
        var hidden=new ProbeLoader(true);
        check(hidden.getResourceAsStream("org/objectweb/asm/Opcodes.class")==null);
        check(hidden.loadClass(Opcodes.class.getName())==Opcodes.class);
        hidden.probe(raw,active);

        // A valid class with the same lookup method but an unknown fingerprint.
        node.sourceFile="ChangedBytecode.java";
        var writer=new ClassWriter(reader,0);
        node.accept(writer);
        byte[] changed=writer.toByteArray();
        check(!Arrays.equals(raw,changed));
        new ProbeLoader(false).probe(changed,false);

        // A second copy of the exact ASM class must still fail the identity guard.
        var split=new ProbeLoader(false);
        var asm=bytes(Opcodes.class);
        var other=split.define(Opcodes.class,asm);
        check(other!=Opcodes.class && split.loadClass(Opcodes.class.getName())==other);
        check(Arrays.equals(asm,bytes(other)));
        split.probe(raw,false);
        return stream.toArray(AbstractInsnNode[]::new);
    }

    public static void main(String[] args)throws Exception{
        boolean active=Boolean.parseBoolean(args[0]);
        boolean cached=hasCache(Bytecode.class);
        check(cached==active);
        int[] codes=new int[1050];
        for(int i=0;i<codes.length;i++)codes[i]=i-256;
        codes[0]=Integer.MAX_VALUE;codes[1]=Integer.MIN_VALUE;
        String[] expected=new String[codes.length];
        for(int i=0;i<expected.length;i++)expected[i]=expected(codes[i]);
        int rounds=2;
        try(var pool=Executors.newFixedThreadPool(4)){
            var tests=new ArrayList<Future<?>>();
            for(int thread=0;thread<4;thread++){
                int shift=thread*167;
                tests.add(pool.submit(()->{
                    for(int repeat=0;repeat<rounds;repeat++)for(int n=0;n<codes.length;n++){
                        int i=(n+shift)%codes.length;
                        check(expected[i].equals(Bytecode.getOpcodeName(codes[i])));
                        check(expected[i].equals(Bytecode.getOpcodeName(new InsnNode(codes[i]))));
                    }
                }));
            }
            for(var test:tests)test.get();
        }
        check(Bytecode.getOpcodeName((AbstractInsnNode)null).isEmpty());
        int used=0;
        if(cached){
            var field=Bytecode.class.getDeclaredField("fastdfu$opcodeNames");
            field.setAccessible(true);
            var table=(AtomicReferenceArray<?>)field.get(null);
            check(table.length()==256);
            for(int i=0;i<table.length();i++){
                String name=expected(i);
                String wanted=i==0 || name.equals(Integer.toString(i)) ? null : name;
                if(!Objects.equals(wanted,table.get(i)))throw new AssertionError("Wrong cache entry "+i);
                if(wanted!=null)used++;
            }
        }
        var list=replay(active);
        for(var insn:list)check(expected[insn.getOpcode()+256].equals(Bytecode.getOpcodeName(insn)));
        int calls=32000,expectedSum=0;
        for(int i=0;i<calls;i++)expectedSum+=expected[list[i%list.length].getOpcode()+256].length();
        var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        int sum=0;
        long start=System.nanoTime(),mem=bean.getCurrentThreadAllocatedBytes();
        for(int i=0;i<calls;i++)sum+=Bytecode.getOpcodeName(list[i%list.length]).length();
        long elapsed=System.nanoTime()-start,bytes=bean.getCurrentThreadAllocatedBytes()-mem;
        check(sum==expectedSum);
        System.out.println("jdk="+Runtime.version().feature()+" cache="+cached+" slots="+used+
                " checks="+(8*rounds*codes.length+1)+" mismatches=0 calls="+calls+
                " stream_nodes="+list.length+" loader_cases=3"+
                " elapsed_us="+elapsed/1000+" allocated_B="+bytes+" length_sum="+sum);
    }
}

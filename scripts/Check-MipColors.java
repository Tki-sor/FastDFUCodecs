import dev.fastdfu.Stats;
import dev.fastdfu.Options;
import dev.fastdfu.transform.MipPatch;
import java.lang.invoke.*;
import java.util.*;
import java.util.concurrent.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** JDK 21+. Supply the game, the installed Sodium nested mod, the release and ASM on the class path. */
class CheckMipColors extends ClassLoader {
    static final String SOURCE="net/caffeinemc/mods/sodium/mixin/features/textures/mipmaps/MipmapGeneratorMixin";
    static final String OWNER="net/minecraft/client/renderer/texture/MipmapGenerator";
    static void check(boolean ok){if(!ok)throw new AssertionError("Mipmap mismatch");}
    static ClassNode merged(int flags,boolean rename)throws Exception{
        var node=new ClassNode();
        try(var in=CheckMipColors.class.getResourceAsStream("/"+SOURCE+".class")){
            Map<String,String> mappings=new HashMap<>();
            mappings.put(SOURCE,OWNER);
            if(rename)mappings.put(SOURCE+".averageRgb(III)I","renamed$average");
            new ClassReader(in).accept(new ClassRemapper(node,new SimpleRemapper(mappings)),flags);
        }
        return node;
    }
    static void reject(ClassNode node){
        try{MipPatch.apply(node);throw new AssertionError("Accepted change");}
        catch(IllegalStateException expected){}
    }
    static MethodNode method(ClassNode node,String name){
        return node.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }
    MethodHandle load(ClassNode node)throws Throwable{
        var out=new ClassWriter(0);
        node.accept(out);
        byte[] bytes=out.toByteArray();
        Class<?> type=defineClass(OWNER.replace('/','.'),bytes,0,bytes.length);
        var lookup=MethodHandles.privateLookupIn(type,MethodHandles.lookup());
        return lookup.findStatic(type,"weightedAverageColor",MethodType.methodType(int.class,int.class,int.class));
    }
    static long run(MethodHandle fn,int[] a,int[] b,int repeat)throws Throwable{
        long total=0;
        for(int n=0;n<repeat;n++)for(int i=0;i<a.length;i++)total+=(int)fn.invokeExact(a[i],b[i]);
        return total;
    }
    public static void main(String[] args)throws Throwable{
        check(MipPatch.available());
        var invalid=merged(0,false);
        method(invalid,"averageRgb").instructions.insert(new InsnNode(NOP));
        reject(invalid);
        var changed=merged(0,false);
        for(var n:method(changed,"averageRgb").instructions)if(n instanceof LdcInsnNode c)c.cst=0.75f;
        reject(changed);
        var renamed=merged(ClassReader.EXPAND_FRAMES,true);
        MipPatch.apply(renamed);
        reject(renamed);
        new CheckMipColors().load(renamed);
        var node=merged(0,false);
        var original=new CheckMipColors().load(node);
        MipPatch.apply(node);
        reject(node);
        var patched=new CheckMipColors().load(node);
        var random=new Random(123456);
        int[] a=new int[65536],b=new int[a.length];
        for(int i=0;i<a.length;i++){
            a[i]=random.nextInt();b[i]=(random.nextInt()&0xffffff)|(a[i]&0xff000000);
        }
        try(var pool=Executors.newFixedThreadPool(4)){
            var tests=new ArrayList<Future<Long>>();
            for(int i=0;i<4;i++)tests.add(pool.submit(()->{
                try{return run(patched,a,b,1);}catch(Throwable ex){throw new AssertionError(ex);}
            }));
            long expected=run(original,a,b,1);
            for(var test:tests)check(test.get()==expected);
        }
        long checks=0;
        for(int alpha=0;alpha<256;alpha++)for(int pair=0;pair<65536;pair++){
            int x=pair>>>8,y=pair&255;
            // All 65,536 ordered pairs on each independent channel at every alpha.
            int first=(alpha<<24)|(x<<16)|((x^85)<<8)|((x+39)&255);
            int second=(alpha<<24)|(y<<16)|((y^170)<<8)|((y+13)&255);
            check((int)original.invokeExact(first,second)==(int)patched.invokeExact(first,second));
            checks++;
        }
        for(int i=0;i<262144;i++){
            int x=random.nextInt(),y=random.nextInt();
            check((int)original.invokeExact(x,y)==(int)patched.invokeExact(x,y));
            checks++;
        }
        check(Stats.MIP_TABLE.count()==1 && Stats.MIP_MISMATCH.count()==0);
        check((Stats.MIP_CHECKED.count()>0)==Options.VERIFY_MIP_COLORS);
        System.out.println("jdk="+Runtime.version().feature()+" verify="+Options.VERIFY_MIP_COLORS+
                " checks="+checks+" rejected=4 concurrent=4 mismatches=0 tables="+Stats.MIP_TABLE.count());
        if(Options.VERIFY_MIP_COLORS)return;
        long expected=run(original,a,b,32);
        check(run(patched,a,b,32)==expected);
        for(int i=1;i<=6;i++)for(int mode:new int[]{i&1,1-(i&1)}){
            long begin=System.nanoTime();
            long sum=run(mode==0?original:patched,a,b,32);
            long elapsed=System.nanoTime()-begin;
            check(sum==expected);
            System.out.println("pass="+i+" patched="+(mode==1)+" pairs="+(32*a.length)+" wall_us="+elapsed/1000+" sum="+sum);
        }
    }
}

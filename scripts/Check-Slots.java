package dev.fastdfu.transform;

import dev.fastdfu.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.security.*;
import java.util.zip.*;
import static org.objectweb.asm.Opcodes.*;

/** Offline fixture. Read only the referenced class bytes. Inject copies of the
 * actual external handlers into the observed method locations, as a synthetic
 * post-merge class. This is not a Mixin engine invocation or a client run. */
final class CheckSlots {
    static final String C="top/theillusivec4/curios/mixin/CuriosImplMixinHooks", T="net/minecraft/tags/TagKey", I="net/minecraft/tags/ItemTags";
    static final String H="fastdfu$slotKey", L="lambda$static$8";
    static final String CIR="org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    static final Map<String,String> names=Map.of(C,"SlotTagsAnchor",T,"SlotTagKeyAnchor",I,"SlotItemTagsAnchor");
    static final Set<String> others=Set.of(C.replace('/','.'),T.replace('/','.'));
    static int flags;
    static int failures,verified,merged;
    static void expect(boolean ok){if(!ok)throw new AssertionError();}
    static ClassNode read(String name)throws Exception{
        var n=new ClassNode();
        new ClassReader(name).accept(n,flags);
        return n;
    }
    static byte[] fixture(boolean tag)throws Exception{
        String path=System.getProperty(tag?"fixtures.moonlight":"fixtures.iron");
        try(var zip=new ZipFile(path)){
            if(!tag){
                var entry=zip.getEntry("io/redspace/ironsspellbooks/mixin/CurioHooksMixin.class");
                try(var in=zip.getInputStream(Objects.requireNonNull(entry))){return in.readNBytes(65536);}
            }
            var jars=zip.stream().filter(e->e.getName().endsWith("/codecui-neoforge-1.21.1-1.4.7.jar")).toList();
            expect(jars.size()==1);
            try(var nested=new ZipInputStream(zip.getInputStream(jars.getFirst()))){
                for(ZipEntry e;(e=nested.getNextEntry())!=null;){
                    if(e.getName().equals("net/mehvahdjukaar/codecui/mixins/TagKeyCodecMixin.class"))
                        return nested.readNBytes(65536);
                }
            }
        }
        throw new AssertionError("Missing CodecUI fixture");
    }
    static ClassNode external(boolean tag,String hash)throws Exception{
        var n=new ClassNode();
        byte[] raw=fixture(tag);
        expect(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)).equals(hash));
        new ClassReader(raw).accept(n,flags);
        return n;
    }
    static MethodNode method(ClassNode n,String name){
        return n.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }
    static byte[] methods(ClassNode node){
        var m=new ClassNode();
        node.methods.stream().filter(x->!L.equals(x.name)&&!H.equals(x.name)).forEach(m.methods::add);
        return RadioPatch.methods(m);
    }
    static byte[] bytes(ClassNode n){
        var w=new ClassWriter(0); n.accept(w);return w.toByteArray();
    }
    static void handlers(ClassNode key,ClassNode curio)throws Exception{
        var tag=external(true,"ec4901a27613c2eaca1c0ecc1b6dd4fe3b2c6debd2aca468628ae6777b2d167e");
        for(boolean hashes:new boolean[]{false,true}){
            MethodNode origin=method(key,hashes?"hashedCodec":"codec");
            MethodNode handler=method(tag,hashes?"codecui$tagHashedCodec":"codecui$tagCodec");
            handler.name="modifyReturnValue$mix$"+handler.name;
            key.methods.add(handler);
            var added=new InsnList();
            added.add(new VarInsnNode(ALOAD,0));
            added.add(new MethodInsnNode(INVOKESTATIC,T,handler.name,handler.desc,false));
            var ret=Arrays.stream(origin.instructions.toArray()).filter(o->o.getOpcode()==ARETURN).findFirst().orElseThrow();
            origin.instructions.insertBefore(ret,added);
        }
        var iron=external(false,"8d9b68b51c297bae6b00c47ceb42a29094004453a1926122ab7479d0dbc5781e");
        var handler=method(iron,"killGenericCurio");
        handler.name="handler$mix$"+handler.name;
        curio.methods.add(handler);
        var target=method(curio,"isStackValid");
        var pre=new MethodNode();
        Label fallthrough=new Label();
        pre.visitTypeInsn(NEW,CIR);
        pre.visitInsn(DUP);
        pre.visitLdcInsn("isStackValid");
        pre.visitInsn(ICONST_1);
        pre.visitMethodInsn(INVOKESPECIAL,CIR,"<init>","(Ljava/lang/String;Z)V",false);
        pre.visitVarInsn(ASTORE,target.maxLocals);
        pre.visitVarInsn(ALOAD,0);
        pre.visitVarInsn(ALOAD,1);
        pre.visitVarInsn(ALOAD,target.maxLocals);
        pre.visitMethodInsn(INVOKESTATIC,C,handler.name,handler.desc,false);
        pre.visitVarInsn(ALOAD,target.maxLocals);
        pre.visitMethodInsn(INVOKEVIRTUAL,CIR,"isCancelled","()Z",false);
        pre.visitJumpInsn(IFEQ,fallthrough);
        pre.visitVarInsn(ALOAD,target.maxLocals++);
        pre.visitMethodInsn(INVOKEVIRTUAL,CIR,"getReturnValueZ","()Z",false);
        pre.visitInsn(IRETURN);
        pre.visitLabel(fallthrough);
        target.instructions.insert(pre.instructions);
        target.maxStack=Math.max(target.maxStack,4);
        for(var n:List.of(key,curio))for(var m:n.methods)if(m.name.contains("$mix$") ||
                Set.of("isStackValid","codec","hashedCodec").contains(m.name))
            new Analyzer<BasicValue>(new BasicVerifier()).analyze(n.name,m);
    }
    static Plugin init(Set<String> other){
        var result=new Plugin();result.onLoad("dev.fastdfu.mixin");
        result.acceptTargets(Set.of(),other);
        return result;
    }
    static void visit(Plugin plugin,ClassNode n){
        String mixin="dev.fastdfu.mixin."+names.get(n.name);
        String owner=n.name.replace('/','.');
        expect(plugin.shouldApplyMixin(owner,mixin));
        plugin.postApply(owner,n,mixin,null);
    }
    static void merge(boolean mix,boolean reverse)throws Exception{
        var plugin=init(mix?others:Set.of());
        var selected=plugin.getMixins().stream().filter(SlotTagPatch::anchor).toList();
        expect(selected.size()==names.size() && new HashSet<>(selected).equals(new HashSet<>(names.values())));
        var key=read(T);var item=read(I);var curio=read(C);
        if(mix)handlers(key,curio);
        var keyCopy=bytes(key);
        var itemCopy=bytes(item);
        var untouched=methods(curio);
        visit(plugin,reverse?item:key);
        visit(plugin,reverse?key:item);
        visit(plugin,curio);
        expect(Arrays.equals(keyCopy,bytes(key)) && Arrays.equals(itemCopy,bytes(item)));
        expect(Arrays.equals(untouched,methods(curio)));
        for(String n:List.of(H,L))new Analyzer<BasicValue>(new BasicVerifier()).analyze(C,method(curio,n));
        var ops=Arrays.stream(method(curio,L).instructions.toArray()).filter(i->i instanceof MethodInsnNode)
                .map(i->((MethodInsnNode)i).name).toList();
        expect(ops.equals(List.of("slotContext","identifier","fromNamespaceAndPath",H,"fromNamespaceAndPath",H,"stack","is","is")));
        merged++;
    }
    static void reject(Runnable f){
        try{f.run();}catch(IllegalStateException expected){failures++;return;}
        throw new AssertionError("Changed input accepted");
    }
    static void bad(String owner,Consumer<ClassNode> edit)throws Exception{
        var p=new SlotTagPatch();
        var c=read(C);var k=read(T);var i=read(I);
        handlers(k,c);
        ClassNode n=Map.of(T,k,I,i,C,c).get(owner);
        var prior=bytes(n);
        edit.accept(n);
        var before=bytes(n);
        expect(!Arrays.equals(before,prior));
        var original=bytes(c);
        if(T.equals(owner))reject(()->p.tagKey(k));else p.tagKey(k);
        if(I.equals(owner))reject(()->p.itemTags(i));else p.itemTags(i);
        reject(()->p.apply(c));
        expect(Arrays.equals(before,bytes(n)) && Arrays.equals(original,bytes(c)));
    }
    static void negative()throws Exception{
        for(String n:List.of(T,I,C)){
            bad(n,c->c.name+="2");
            bad(n,c->c.version=V17);
            bad(n,c->c.access^=ACC_FINAL);
            bad(n,c->c.fields.getFirst().access^=ACC_FINAL);
            bad(n,c->c.methods.getFirst().access^=ACC_SYNCHRONIZED);
            bad(n,c->c.methods.getFirst().instructions.insert(new InsnNode(NOP)));
            bad(n,c->c.methods.add(new MethodNode(ACC_PRIVATE|ACC_STATIC,H,"()V",null,null)));
            bad(n,c->c.methods.add(new MethodNode(ACC_PRIVATE|ACC_STATIC,"extra","()V",null,null)));
            bad(n,c->c.methods.add(c.methods.getFirst()));
            bad(n,c->method(c,"<clinit>").instructions.insert(new InsnNode(NOP)));
        }
        for(var method:List.of("<init>","create","location","registry","hashCode","equals"))
            bad(T,c->method(c,method).instructions.insert(new InsnNode(NOP)));
        bad(T,c->method(c,"codec").instructions.insert(new FieldInsnNode(PUTSTATIC,T,"VALUES","Ljava/lang/Object;")));
        bad(T,c->method(c,"modifyReturnValue$mix$codecui$tagCodec").access^=ACC_PUBLIC);
        bad(C,c->method(c,"handler$mix$killGenericCurio").access^=ACC_STATIC);
        bad(C,c->method(c,L).access^=ACC_SYNTHETIC);
        bad(C,c->method(c,L).desc="()Z");
        bad(C,c->method(c,L).name+="x");
        bad(C,c->method(c,L).instructions.insert(new InsnNode(NOP)));
        bad(C,c->c.methods.add(new MethodNode(ACC_PRIVATE|ACC_STATIC,L,"()V",null,null)));
        bad(C,c->Arrays.stream(method(c,L).instructions.toArray()).filter(x->x instanceof JumpInsnNode).findFirst()
                .ifPresent(x->((JumpInsnNode)x).setOpcode(IFEQ)));
        bad(C,c->{
            var m=method(c,L);
            var first=new LabelNode();var second=new LabelNode();
            m.instructions.insert(first);m.instructions.add(second);
            m.tryCatchBlocks.add(new TryCatchBlockNode(first,second,first,"java/lang/Throwable"));
        });
        bad(I,c->method(c,"create").instructions.insert(new InsnNode(NOP)));
        for(String name:List.of("hashCode","equals"))bad(T,c->{
            var m=method(c,name);
            var dyn=(InvokeDynamicInsnNode)Arrays.stream(m.instructions.toArray()).filter(x->x instanceof InvokeDynamicInsnNode).findFirst().orElseThrow();
            dyn.bsmArgs[1]="different";
        });
        var plan=init(Set.of(I.replace('/','.')));
        expect(plan.getMixins().stream().noneMatch(SlotTagPatch::anchor));
        for(int mask=0;mask<4;mask++){
            var gate=new SlotTagPatch();
            var curio=read(C);
            if((mask&1)!=0)gate.tagKey(read(T));
            if((mask&2)!=0)gate.itemTags(read(I));
            if(mask==3)gate.tagKey(read(T));
            var before=bytes(curio);
            reject(()->gate.apply(curio));
            gate.tagKey(read(T));gate.itemTags(read(I));
            reject(()->gate.apply(curio));
            expect(Arrays.equals(before,bytes(curio)));
        }
    }
    static void concurrent()throws Exception{
        try(var exec=Executors.newFixedThreadPool(3)){
            for(int n=0;n<8;n++){
                var s=new SlotTagPatch();
                var one=read(T);var two=read(I);var c=read(C);
                var start=new CountDownLatch(1);
                Future<?> first=exec.submit(()->{start.await();s.tagKey(one);return null;});
                Future<?> second=exec.submit(()->{start.await();s.itemTags(two);return null;});
                start.countDown();
                first.get();second.get();
                var c2=read(C);
                var next=new CountDownLatch(1);
                Function<ClassNode,Callable<Boolean>> job=target->()->{
                    next.await();try{s.apply(target);return true;}catch(IllegalStateException skip){return false;}
                };
                var left=exec.submit(job.apply(c));var right=exec.submit(job.apply(c2));
                next.countDown();expect(left.get() ^ right.get());
                verified++;
            }
        }
    }
    public static void main(String[] args)throws Exception{
        boolean selected=Options.ENABLED && Options.SLOT_TAGS && !Options.STRICT && SlotTagPatch.available();
        expect(args.length==1 && Boolean.toString(selected).equals(args[0]));
        if(!selected){
            expect(init(others).getMixins().stream().noneMatch(SlotTagPatch::anchor));
            System.out.println("mode=off enabled="+Options.ENABLED+" slotTags="+Options.SLOT_TAGS+" strict="+Options.STRICT+" available="+SlotTagPatch.available());
            return;
        }
        for(int f:new int[]{0,ClassReader.EXPAND_FRAMES}){
            flags=f;
            for(boolean changed:new boolean[]{false,true})for(boolean reverse:new boolean[]{false,true})merge(changed,reverse);
            negative();
            concurrent();
        }
        System.out.println("ok jdk="+Runtime.version().feature()+" readers=2 installs="+merged+" races="+verified+
            " expected_rejects="+failures+" extra_methods_preserved=true factories_preserved=true gate_closed_on_error=true mismatches=0");
    }
}

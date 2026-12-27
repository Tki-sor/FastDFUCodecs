package dev.fastdfu.transform;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/**
 * JDK 21+. Set CP to ASM core/tree, Guava and the 1.21.1 NeoForge mod.
 * javac --release 21 -proc:none -cp "$CP" -d build/check scripts/Check-Bootstrap.java
 * java -Xverify:all -cp "build/check;$CP" dev.fastdfu.transform.CheckBootstrap client.jar merged.jar
 * Pass the game JARs as arguments, never on the class path.
 * Define only the game method under test and a stand-in for its DFU receiver.
 */
final class CheckBootstrap extends ClassLoader {
    private static final String OWNER="net/minecraft/util/datafix/DataFixers";
    private static final String RESULT="com/mojang/datafixers/DataFixerBuilder$Result";
    private static final String DESC="(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;";
    private static final String THREAD="Datafixer Bootstrap";
    private static int rejected, workers;

    CheckBootstrap(){super(CheckBootstrap.class.getClassLoader());}

    private static void check(boolean ok,String cause){
        if(!ok)throw new AssertionError(cause);
    }

    private static byte[] original(Path file)throws Exception{
        try(var jar=new JarFile(file.toFile(),false)){
            var entry=jar.getJarEntry(OWNER+".class");
            if(entry==null)throw new IllegalArgumentException("Missing DataFixers in "+file.getFileName());
            try(var in=jar.getInputStream(entry)){return in.readAllBytes();}
        }
    }

    private static ClassNode read(byte[] original,int flags){
        var node=new ClassNode();
        new ClassReader(original).accept(node,flags);
        return node;
    }

    private static byte[] bytes(ClassNode node){
        var writer=new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static MethodNode body(ClassNode node){
        return node.methods.stream().filter(m->m.name.equals("optimize") && m.desc.equals(DESC))
                .findFirst().orElseThrow();
    }

    private static List<AbstractInsnNode> code(MethodNode method){
        var ops=new ArrayList<AbstractInsnNode>();
        for(var op:method.instructions)if(op.getOpcode()>=0)ops.add(op);
        return ops;
    }

    private static void reject(ClassNode node,String why){
        byte[] before=bytes(node);
        try{
            BootstrapPatch.apply(node);
            throw new AssertionError("Accepted "+why);
        }catch(IllegalStateException expected){
            check(Arrays.equals(before,bytes(node)),"Partial rewrite of "+why);
            rejected++;
        }
    }

    private static void negative(byte[] raw){
        // Keep the full class and other methods in every fixture.
        var node=read(raw,0);
        node.name+="$Other";
        reject(node,"foreign owner");
        node=read(raw,0);
        node.methods.remove(body(node));
        reject(node,"absent method");
        node=read(raw,0);
        node.methods.add(body(read(raw,0)));
        reject(node,"duplicate method");
        var edits=new LinkedHashMap<String,Consumer<MethodNode>>();
        edits.put("name",m->m.name="optimizeOther");
        edits.put("descriptor",m->m.desc=DESC.replace("Set","Collection"));
        edits.put("nonstatic",m->m.access&=~ACC_STATIC);
        edits.put("private",m->m.access=(m.access&~ACC_PUBLIC)|ACC_PRIVATE);
        edits.put("synchronized",m->m.access|=ACC_SYNCHRONIZED);
        edits.put("handler",m->{
            var start=new LabelNode();
            var end=new LabelNode();
            var handler=new LabelNode();
            m.instructions.insert(start);
            m.instructions.insert(code(m).get(20),end);
            m.instructions.insertBefore(code(m).getLast(),handler);
            m.tryCatchBlocks.add(new TryCatchBlockNode(start,end,handler,"java/lang/Throwable"));
        });
        edits.put("wrong branch",m->{
            var other=new LabelNode();
            m.instructions.insertBefore(code(m).get(5),other);
            ((JumpInsnNode)code(m).get(2)).label=other;
        });
        edits.put("inverted branch",m->((JumpInsnNode)code(m).get(2)).setOpcode(IFNE));
        edits.put("builder type",m->((TypeInsnNode)code(m).get(6)).desc+="$Other");
        edits.put("name format",m->((LdcInsnNode)code(m).get(9)).cst=THREAD+"%d");
        edits.put("daemon false",m->m.instructions.set(code(m).get(11),new InsnNode(ICONST_0)));
        edits.put("another priority",m->m.instructions.set(code(m).get(13),new InsnNode(ICONST_3)));
        edits.put("another field",m->((FieldInsnNode)code(m).get(18)).name+="$changed");
        edits.put("field type",m->((FieldInsnNode)code(m).get(18)).desc="Ljava/lang/Object;");
        edits.put("field owner",m->((FieldInsnNode)code(m).get(18)).owner+="$Other");
        var ops=code(body(read(raw,0)));
        for(int i=0;i<ops.size();i++){
            int pos=i;
            edits.put("extra instruction "+i,m->m.instructions.insert(code(m).get(pos),new InsnNode(NOP)));
            edits.put("replacement "+i,m->m.instructions.set(code(m).get(pos),new InsnNode(NOP)));
            if(ops.get(i) instanceof VarInsnNode)
                edits.put("wrong slot "+i,m->((VarInsnNode)code(m).get(pos)).var^=1);
            if(ops.get(i) instanceof MethodInsnNode){
                edits.put("invocation owner "+i,m->((MethodInsnNode)code(m).get(pos)).owner+="$Other");
                edits.put("invocation name "+i,m->((MethodInsnNode)code(m).get(pos)).name+="$changed");
                edits.put("invocation descriptor "+i,m->{
                    var call=(MethodInsnNode)code(m).get(pos);
                    call.desc=call.desc.replace("(","(I");
                });
                edits.put("invocation opcode "+i,m->{
                    var call=(MethodInsnNode)code(m).get(pos);
                    call.setOpcode(call.getOpcode()==INVOKESTATIC?INVOKEVIRTUAL:INVOKESTATIC);
                });
                edits.put("interface flag "+i,m->{
                    var call=(MethodInsnNode)code(m).get(pos);
                    call.itf=!call.itf;
                });
            }
        }
        var unmodified=bytes(read(raw,0));
        edits.forEach((why,change)->{
            var altered=read(raw,0);
            change.accept(body(altered));
            check(!Arrays.equals(unmodified,bytes(altered)),"Ineffective fixture "+why);
            reject(altered,why);
        });
    }

    /** Public so the isolated mock receiver can inherit this exact JVM signature. */
    public static class Probe {
        Set<?> seen;
        ExecutorService pool;
        int calls;
        final CompletableFuture<Object> answer=new CompletableFuture<>();
        RuntimeException failure;
        public CompletableFuture<?> optimize(Set<?> types,Executor executor){
            seen=types;
            pool=(ExecutorService)executor;
            calls++;
            if(failure!=null)throw failure;
            return answer;
        }
    }

    private Class<?> define(ClassWriter out){
        byte[] bytes=out.toByteArray();
        return defineClass(null,bytes,0,bytes.length);
    }

    private Probe mock()throws Exception{
        var out=new ClassWriter(0);
        String parent=Type.getInternalName(Probe.class);
        out.visit(V21,ACC_PUBLIC|ACC_SUPER,RESULT,null,parent,null);
        var ctor=out.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        ctor.visitCode();
        ctor.visitVarInsn(ALOAD,0);
        ctor.visitMethodInsn(INVOKESPECIAL,parent,"<init>","()V",false);
        ctor.visitInsn(RETURN);
        ctor.visitMaxs(1,1);
        ctor.visitEnd();
        out.visitEnd();
        return (Probe)define(out).getConstructor().newInstance();
    }

    private void exercise(ClassNode node,int priority)throws Throwable{
        var receiver=mock();
        var out=new ClassWriter(0);
        out.visit(node.version,ACC_PUBLIC|ACC_SUPER,OWNER,null,"java/lang/Object",null);
        out.visitField(ACC_PUBLIC|ACC_STATIC,"DATA_FIXER","L"+RESULT+";",null,null).visitEnd();
        body(node).accept(out);
        out.visitEnd();
        Class<?> type=define(out);
        var field=type.getField("DATA_FIXER");
        field.set(null,receiver);
        var handle=MethodHandles.publicLookup().findStatic(type,"optimize",
                MethodType.methodType(CompletableFuture.class,Set.class));
        var empty=(CompletableFuture<?>)handle.invokeExact(Set.of());
        check(empty.isDone() && empty.join()==null && receiver.calls==0,"Empty branch");
        try{
            var bad=(CompletableFuture<?>)handle.invokeExact((Set<?>)null);
            throw new AssertionError("Accepted null "+bad);
        }catch(NullPointerException expected){check(receiver.calls==0,"Null delegated");}
        var token=new IllegalArgumentException("sentinel");
        for(int mode=0;mode<4;mode++){
            var probe=(Probe)receiver.getClass().getConstructor().newInstance();
            field.set(null,probe);
            Set<Object> types=Set.of(new Object());
            if(mode==3)probe.failure=token;
            try{
                CompletableFuture<?> future;
                try{
                    future=(CompletableFuture<?>)handle.invokeExact(types);
                    check(mode!=3,"Swallowed synchronous exception");
                }catch(IllegalArgumentException ex){
                    check(mode==3 && ex==token,"Changed synchronous exception");
                    continue;
                }
                check(future==probe.answer && !future.isDone(),"Future identity or premature completion");
                if(mode==0){
                    // Use the real Guava thread factory and JDK single-thread executor.
                    var first=probe.pool.submit(Thread::currentThread);
                    var next=probe.pool.submit(Thread::currentThread);
                    Thread worker=first.get(180,TimeUnit.SECONDS);
                    check(worker==next.get(180,TimeUnit.SECONDS) && worker!=Thread.currentThread(),"Not one worker");
                    check(worker.getPriority()==priority && worker.isDaemon() && THREAD.equals(worker.getName()),
                            "Wrong worker metadata");
                    workers++;
                    probe.answer.complete(types);
                    check(future.join()==types,"Changed result");
                }else if(mode==1){
                    probe.answer.completeExceptionally(token);
                    try{future.join();throw new AssertionError("Swallowed async failure");}
                    catch(CompletionException e){check(e.getCause()==token,"Changed async cause");}
                }else{
                    check(future.cancel(false) && probe.answer.isCancelled(),"Cancellation");
                }
            }finally{
                if(probe.pool!=null)probe.pool.shutdownNow();
                check(probe.calls==1 && probe.seen==types && probe.pool!=null,"DFU delegation");
            }
        }
    }

    private static void test(Path file)throws Throwable{
        byte[] raw=original(file);
        rejected=0;
        workers=0;
        for(int flags:new int[]{0,ClassReader.EXPAND_FRAMES|ClassReader.SKIP_DEBUG}){
            var node=read(raw,flags);
            var reference=read(raw,flags);
            var method=body(reference);
            var ops=code(method);
            check(ops.size()==23 && ops.get(11).getOpcode()==ICONST_1 && ops.get(13).getOpcode()==ICONST_1
                    && ((MethodInsnNode)ops.get(14)).name.equals("setPriority"),"Unexpected game version");
            // Compare two complete, canonically re-emitted classes. Preserve all other methods,
            // fields, frames and metadata. Only this single immediate operand may change.
            var before=bytes(reference);
            method.instructions.set(ops.get(13),new InsnNode(ICONST_5));
            new CheckBootstrap().exercise(node,Thread.MIN_PRIORITY);
            BootstrapPatch.apply(node);
            var after=bytes(node);
            check(Arrays.equals(bytes(reference),after),"Unexpected change outside priority");
            int offset=Arrays.mismatch(before,after);
            check(offset>=0 && before.length==after.length && before[offset]==ICONST_1 && after[offset]==ICONST_5
                    && Arrays.equals(before,offset+1,before.length,after,offset+1,after.length),"Not a one-byte edit");
            new CheckBootstrap().exercise(node,Thread.NORM_PRIORITY);
            reject(node,"second application");
        }
        negative(raw);
        String sha=HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
        System.out.printf("jdk=%d input=%s class_sha256=%s readers=2 workers=%d priorities=1,5 daemon=true "
                +"empty=ok null=ok identity=ok cancellation=ok exceptions=ok rejected=%d partial=0 mismatches=0%n",
                Runtime.version().feature(),file.getFileName(),sha,workers,rejected);
    }

    public static void main(String[] args)throws Throwable{
        if(args.length==0)throw new IllegalArgumentException("Pass one or more game JARs");
        for(String arg:args)test(Path.of(arg));
    }
}

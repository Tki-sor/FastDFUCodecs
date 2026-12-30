package dev.fastdfu.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** 1.21.1 NeoForge only. Keep both private consumers, per-slot comparisons,
 * every ItemStack.copy operation and listener dispatch in their original order. */
public final class MenuCopyPatch {
    static final String OWNER="net/minecraft/world/inventory/AbstractContainerMenu";
    static final String STACK="net/minecraft/world/item/ItemStack";
    static final String HOLDER="dev/fastdfu/MenuCopy";
    private static final String ARGS="(IL"+STACK+";Ljava/util/function/Supplier;)V";
    private static final String CALLBACK="(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";
    private static final String SUPPLIERS="com/google/common/base/Suppliers";
    private MenuCopyPatch(){}

    private static final class Pin {
        static final byte[] raw=RadioPatch.verified(OWNER,"4D70E437F94FF4D448E17FCC9D287EA400EF716E34B2ADC308A01CF4E688F893");
        static final boolean ready=raw!=null &&
                RadioPatch.verified(SUPPLIERS,"246E80AE5C7A7D185F710D2DA218508124C3E5F96AC340A798F9468F2F649AEA")!=null &&
                RadioPatch.verified(SUPPLIERS+"$NonSerializableMemoizingSupplier","5B32962E43329DDEEADE2AEDD0A726AD4405AAC371D92BE2E63BDC6318717639")!=null;
    }
    public static boolean available(){return Pin.ready;}
    private static void require(boolean condition){
        if(!condition)throw new IllegalStateException("Unknown menu slot-copy usage");
    }
    private static MethodNode method(ClassNode node,String name,String desc,int flags){
        var candidates=node.methods.stream().filter(m->m.name.equals(name)&&m.desc.equals(desc)).toList();
        require(candidates.size()==1 && candidates.getFirst().access==flags);
        return candidates.getFirst();
    }
    private static AbstractInsnNode next(AbstractInsnNode op){
        do{op=op.getNext();}while(op!=null&&op.getOpcode()<0);
        return op;
    }
    private static void consumer(ClassNode node,String name){
        var m=method(node,name,ARGS,ACC_PRIVATE);
        int calls=0;
        for(var op:m.instructions){
            // A listener can be modded (e.g. GeckoLib wraps ItemStack.matches).
            // Prohibit any use of this argument except an immediate Supplier.get.
            if(op instanceof VarInsnNode v && v.var==3){
                require(v.getOpcode()==ALOAD && next(v) instanceof MethodInsnNode call &&
                        call.getOpcode()==INVOKEINTERFACE && call.itf && "java/util/function/Supplier".equals(call.owner)
                        && "get".equals(call.name) && "()Ljava/lang/Object;".equals(call.desc));
                calls++;
            }
            if(op instanceof IincInsnNode inc)require(inc.var!=3);
        }
        require(calls==1);
    }
    private static MethodNode broadcast(ClassNode node){
        return method(node,"broadcastChanges","()V",ACC_PUBLIC);
    }
    private static byte[] normalized(MethodNode method){
        var n=new ClassNode();
        n.methods.add(method);
        return RadioPatch.methods(n);
    }
    private static void verifyBroadcast(ClassNode node,MethodNode live,MethodNode reference){
        byte[] actual=normalized(live);
        if(Arrays.equals(normalized(reference),actual))return;

        // owo may append a synchronization callback at the final RETURN. Build
        // the expected body in a private copy. Keep the entire live callback,
        // including the jump targets, after both loops and away from the holder.
        var returns=Arrays.stream(reference.instructions.toArray())
                .filter(i->i.getOpcode()==RETURN).toList();
        require(returns.size()==1);
        var calls=Arrays.stream(live.instructions.toArray())
                .filter(i->i instanceof MethodInsnNode c && c.getOpcode()==INVOKESPECIAL
                        && !c.itf && OWNER.equals(c.owner) && CALLBACK.equals(c.desc)
                        && c.name.matches("handler\\$[a-z0-9]+\\$owo\\$syncOnSendContentUpdates"))
                .map(i->(MethodInsnNode)i).toList();
        require(calls.size()==1);
        String handler=calls.getFirst().name;
        var methods=node.methods.stream().filter(m->m.name.equals(handler)&&CALLBACK.equals(m.desc)).toList();
        require(methods.size()==1 && (methods.getFirst().access & ~ACC_SYNTHETIC)==ACC_PRIVATE);
        var extra=new InsnList();
        extra.add(new VarInsnNode(ALOAD,0));
        extra.add(new InsnNode(ACONST_NULL));
        extra.add(new MethodInsnNode(INVOKESPECIAL,OWNER,handler,CALLBACK,false));
        reference.instructions.insertBefore(returns.getFirst(),extra);
        require(Arrays.equals(normalized(reference),actual));
    }
    public static void apply(ClassNode node){
        require(available()&&OWNER.equals(node.name)&&node.version==V21);
        var base=new ClassNode();
        new ClassReader(Pin.raw).accept(base,ClassReader.SKIP_FRAMES|ClassReader.SKIP_DEBUG);
        var method=broadcast(node);
        verifyBroadcast(node,method,broadcast(base));
        require(method.maxLocals>=4 && method.maxStack>=4);
        consumer(node,"triggerSlotListeners");
        consumer(node,"synchronizeSlotToRemote");
        var instructions=method.instructions;
        var frames=new ArrayList<FrameNode>();
        InvokeDynamicInsnNode lambda=null;
        for(var p:instructions){
            if(p instanceof InvokeDynamicInsnNode indy){require(lambda==null);lambda=indy;}
            if(p instanceof FrameNode frame)frames.add(frame);
        }
        require(lambda!=null&&lambda.bsmArgs.length==3&&lambda.bsmArgs[1] instanceof Handle);
        Handle copy=(Handle)lambda.bsmArgs[1];
        require(copy.getTag()==H_INVOKEVIRTUAL&&copy.getOwner().equals(STACK)&&copy.getName().equals("copy")
                &&copy.getDesc().equals("()L"+STACK+";"));
        var memo=next(lambda);
        require(memo instanceof MethodInsnNode call&&SUPPLIERS.equals(call.owner)&&"memoize".equals(call.name));
        var store=next(memo);
        require(store instanceof VarInsnNode v&&v.getOpcode()==ASTORE&&v.var==3);
        require(frames.size()==5);
        var loop=frames.get(0);
        var end=frames.get(1);
        boolean compressed=loop.type==F_APPEND;
        if(compressed){
            require(loop.local.equals(List.of(INTEGER))&&end.type==F_CHOP&&end.local.size()==1);
        }else{
            require((loop.type==F_NEW||loop.type==F_FULL)&&loop.local.equals(List.of(OWNER,INTEGER))
                    &&(end.type==F_NEW||end.type==F_FULL)&&end.local.equals(List.of(OWNER)));
        }
        // Initialize one local per invocation, not per menu or per thread.
        // Recursive broadcasts therefore cannot overwrite the caller's value.
        var init=new InsnList();
        init.add(new TypeInsnNode(NEW,HOLDER));
        init.add(new InsnNode(DUP));
        init.add(new MethodInsnNode(INVOKESPECIAL,HOLDER,"<init>","()V",false));
        init.add(new VarInsnNode(ASTORE,3));
        var reset=new InsnList();
        reset.add(new VarInsnNode(ALOAD,3));
        reset.add(new InsnNode(SWAP));
        reset.add(new InvokeDynamicInsnNode("apply","()Ljava/util/function/Function;",lambda.bsm,
                Type.getMethodType("(Ljava/lang/Object;)Ljava/lang/Object;"),copy,
                Type.getMethodType("(L"+STACK+";)L"+STACK+";")));
        reset.add(new MethodInsnNode(INVOKEVIRTUAL,HOLDER,"begin","(Ljava/lang/Object;Ljava/util/function/Function;)V",false));
        var locals=compressed?new Object[]{INTEGER,TOP,HOLDER}:new Object[]{OWNER,INTEGER,TOP,HOLDER};
        var replacement=new FrameNode(loop.type,locals.length,locals,0,null);

        instructions.insert(init);
        instructions.set(loop,replacement);
        if(compressed)instructions.set(end,new FrameNode(F_CHOP,3,null,0,null));
        instructions.insertBefore(lambda,reset);
        instructions.remove(lambda);
        instructions.remove(memo);
        instructions.remove(store);
        if(method.localVariables!=null)for(var l:method.localVariables)if(l.index==3 && l.desc.contains("Supplier")){
            l.desc="L"+HOLDER+";";
            l.signature=null;
        }
    }
}

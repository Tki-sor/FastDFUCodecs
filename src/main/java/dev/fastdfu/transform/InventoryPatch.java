package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Guarded lookup for the unmodified 1.21.1 Inventory.getItem method body only. */
public final class InventoryPatch {
    private static final String OWNER="net/minecraft/world/entity/player/Inventory";
    private static final String INNER="net/minecraft/core/NonNullList";
    private static final String LIST="java/util/List";
    private static final String STACK="net/minecraft/world/item/ItemStack";
    private static final String DESC="(I)L"+STACK+";";
    private static final String PIN="8AEACBDFD1F94BF308BEBD52C56C09B11BCC9B08CF54676EAFC6314B6FF445B1";
    private InventoryPatch(){}
    public static boolean available(){return RadioPatch.verified(OWNER,PIN)!=null;}
    private static void check(boolean condition){
        if(!condition)throw new IllegalStateException("Unexpected inventory lookup");
    }
    private static MethodNode target(ClassNode node){
        var candidates=node.methods.stream().filter(m->m.name.equals("getItem")&&m.desc.equals(DESC)).toList();
        check(candidates.size()==1);
        return candidates.getFirst();
    }
    private static byte[] normalized(MethodNode method){
        var cls=new ClassNode();
        cls.methods.add(method);
        return RadioPatch.methods(cls);
    }
    public static void apply(ClassNode node){
        check(node.name.equals(OWNER)&&node.version==V21);
        var fields=node.fields.stream().filter(f->f.name.equals("compartments")).toList();
        check(fields.size()==1 && fields.getFirst().desc.equals("Ljava/util/List;")
                && (fields.getFirst().access&ACC_STATIC)==0);
        byte[] raw=RadioPatch.verified(OWNER,PIN);
        check(raw!=null);
        var base=new ClassNode();
        new ClassReader(raw).accept(base,ClassReader.SKIP_FRAMES|ClassReader.SKIP_DEBUG);
        MethodNode lookup=target(node);
        var instructions=lookup.instructions;
        boolean expanded=false,compressed=false;
        for(var insn:instructions)if(insn instanceof FrameNode frame){
            if(frame.type==F_NEW)expanded=true;else compressed=true;
        }
        check(expanded!=compressed && lookup.maxStack>=2 && lookup.maxLocals>=5);
        check(lookup.tryCatchBlocks.isEmpty() && Arrays.equals(normalized(target(base)),normalized(lookup)));
        var ops=Arrays.stream(instructions.toArray()).filter(i->i.getOpcode()>=0).toList();
        check(ops.get(4) instanceof MethodInsnNode call && call.name.equals("iterator")
                && call.owner.equals(LIST) && call.getOpcode()==INVOKEINTERFACE);
        // An extra frame here could change the meaning of a later F_APPEND
        // when our fallback restores the original two entry locals.
        for(var i=instructions.getFirst();i!=ops.get(4);i=i.getNext())check(!(i instanceof FrameNode));
        InsnList hot=hotLoop(expanded?F_NEW:F_FULL);
        instructions.insertBefore(ops.get(4),hot);
    }

    private static InsnList hotLoop(int frame){
        var hot=new InsnList();
        var fallback=new LabelNode();
        var begin=new LabelNode();
        var next=new LabelNode();
        var empty=new LabelNode();
        Object[] base={OWNER,INTEGER};
        Object[] loop={OWNER,INTEGER,LIST,INTEGER};
        Object[] skip={OWNER,INTEGER,LIST,INTEGER,INNER};
        // At entry the original GETFIELD has already captured the exact list.
        // Never reload the field after calling an item's compartment methods.
        hot.add(new InsnNode(DUP));
        hot.add(new MethodInsnNode(INVOKESTATIC,"dev/fastdfu/InventoryParts","indexed","(Ljava/lang/Object;)Z",false));
        hot.add(new JumpInsnNode(IFEQ,fallback));
        hot.add(new VarInsnNode(ASTORE,2));
        hot.add(new InsnNode(ICONST_0));
        hot.add(new VarInsnNode(ISTORE,3));
        hot.add(begin);
        hot.add(new FrameNode(frame,loop.length,loop,0,null));
        hot.add(new VarInsnNode(ILOAD,3));
        hot.add(new VarInsnNode(ALOAD,2));
        hot.add(new MethodInsnNode(INVOKEINTERFACE,LIST,"size","()I",true));
        hot.add(new JumpInsnNode(IF_ICMPGE,empty));
        hot.add(new VarInsnNode(ALOAD,2));
        hot.add(new VarInsnNode(ILOAD,3));
        hot.add(new MethodInsnNode(INVOKEINTERFACE,LIST,"get","(I)Ljava/lang/Object;",true));
        hot.add(new TypeInsnNode(CHECKCAST,INNER));
        hot.add(new VarInsnNode(ASTORE,4));
        hot.add(new VarInsnNode(ILOAD,1));
        hot.add(new VarInsnNode(ALOAD,4));
        hot.add(new MethodInsnNode(INVOKEVIRTUAL,INNER,"size","()I",false));
        hot.add(new JumpInsnNode(IF_ICMPGE,next));
        // Preserve negative indices as well as the exact get invocation.
        hot.add(new VarInsnNode(ALOAD,4));
        hot.add(new VarInsnNode(ILOAD,1));
        hot.add(new MethodInsnNode(INVOKEINTERFACE,LIST,"get","(I)Ljava/lang/Object;",true));
        hot.add(new TypeInsnNode(CHECKCAST,STACK));
        hot.add(new InsnNode(ARETURN));
        hot.add(next);
        hot.add(new FrameNode(frame,skip.length,skip,0,null));
        // The second size() is observable when a mod supplies a dynamic inner list.
        hot.add(new VarInsnNode(ILOAD,1));
        hot.add(new VarInsnNode(ALOAD,4));
        hot.add(new MethodInsnNode(INVOKEVIRTUAL,INNER,"size","()I",false));
        hot.add(new InsnNode(ISUB));
        hot.add(new VarInsnNode(ISTORE,1));
        hot.add(new IincInsnNode(3,1));
        hot.add(new JumpInsnNode(GOTO,begin));
        hot.add(empty);
        hot.add(new FrameNode(frame,loop.length,loop,0,null));
        hot.add(new FieldInsnNode(GETSTATIC,STACK,"EMPTY","L"+STACK+";"));
        hot.add(new InsnNode(ARETURN));
        hot.add(fallback);
        // Reset to entry locals. Vanilla's first compressed frame appends
        // its selected list and iterator, so initialize slot 2 again here.
        hot.add(new FrameNode(frame,base.length,base,1,new Object[]{LIST}));
        hot.add(new InsnNode(ACONST_NULL));
        hot.add(new VarInsnNode(ASTORE,2));
        return hot;
    }
}

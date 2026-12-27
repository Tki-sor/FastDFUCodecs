package dev.fastdfu.opcodes;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Insert a bounded cache before the pinned integer overload. Only cache successful
 * constant names. Keep the original lookup and every other overload untouched.
 * All new runtime references are to java.base.
 */
final class OpcodeTransform {
    private static final String TABLE="fastdfu$opcodeNames";
    private static final String ARRAY="java/util/concurrent/atomic/AtomicReferenceArray";
    private static final String OWNER=OpcodeAgent.TARGET;
    private static final String DESC="(I)Ljava/lang/String;";
    private OpcodeTransform(){}

    static byte[] apply(byte[] raw) {
        var reader=new ClassReader(raw);
        var node=new ClassNode();
        reader.accept(node,0);
        if(!node.name.equals(OWNER) || node.fields.stream().anyMatch(f->f.name.equals(TABLE)))
            throw new IllegalArgumentException("Changed Mixin class");
        var method=node.methods.stream().filter(m->m.name.equals("getOpcodeName") && m.desc.equals(DESC)
                && (m.access&ACC_STATIC)!=0).findFirst().orElseThrow();
        var init=node.methods.stream().filter(m->m.name.equals("<clinit>")).findFirst().orElseThrow();
        node.fields.add(new FieldNode(ACC_PRIVATE|ACC_STATIC|ACC_FINAL|ACC_SYNTHETIC,TABLE,"L"+ARRAY+";",null,null));
        var make=new InsnList();
        make.add(new TypeInsnNode(NEW,ARRAY));
        make.add(new InsnNode(DUP));
        make.add(new IntInsnNode(SIPUSH,256));
        make.add(new MethodInsnNode(INVOKESPECIAL,ARRAY,"<init>","(I)V",false));
        make.add(new FieldInsnNode(PUTSTATIC,OWNER,TABLE,"L"+ARRAY+";"));
        init.instructions.insert(make);
        init.maxStack=Math.max(3,init.maxStack);

        var miss=new LabelNode();
        var slow=new LabelNode();
        var done=new LabelNode();
        var lookup=new InsnList();
        lookup.add(new VarInsnNode(ILOAD,0));
        lookup.add(new JumpInsnNode(IFLE,slow));
        lookup.add(new VarInsnNode(ILOAD,0));
        lookup.add(new IntInsnNode(SIPUSH,256));
        lookup.add(new JumpInsnNode(IF_ICMPGE,slow));
        lookup.add(new FieldInsnNode(GETSTATIC,OWNER,TABLE,"L"+ARRAY+";"));
        lookup.add(new VarInsnNode(ILOAD,0));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL,ARRAY,"get","(I)Ljava/lang/Object;",false));
        lookup.add(new TypeInsnNode(CHECKCAST,"java/lang/String"));
        lookup.add(new InsnNode(DUP));
        lookup.add(new JumpInsnNode(IFNULL,miss));
        lookup.add(new InsnNode(ARETURN));
        lookup.add(miss);
        lookup.add(new FrameNode(F_SAME1,0,null,1,new Object[]{"java/lang/String"}));
        lookup.add(new InsnNode(POP));

        // Use the exact original integer overload on a miss. The original method
        // is a straight-line delegation followed by ARETURN.
        var original=method.instructions.getLast();
        while(original!=null && original.getOpcode()<0)original=original.getPrevious();
        if(original==null || original.getOpcode()!=ARETURN || !method.tryCatchBlocks.isEmpty())
            throw new IllegalStateException("Unexpected opcode lookup");
        for(var ins:method.instructions) {
            if(ins==original)break;
            if(ins.getOpcode()>=0)lookup.add(ins.clone(null));
        }
        lookup.add(new VarInsnNode(ASTORE,1));
        lookup.add(new VarInsnNode(ALOAD,1));
        lookup.add(new InsnNode(ICONST_0));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL,"java/lang/String","charAt","(I)C",false));
        lookup.add(new IntInsnNode(BIPUSH,'A'));
        lookup.add(new JumpInsnNode(IF_ICMPLT,done));
        lookup.add(new FieldInsnNode(GETSTATIC,OWNER,TABLE,"L"+ARRAY+";"));
        lookup.add(new VarInsnNode(ILOAD,0));
        lookup.add(new VarInsnNode(ALOAD,1));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL,ARRAY,"set","(ILjava/lang/Object;)V",false));
        lookup.add(done);
        lookup.add(new FrameNode(F_APPEND,1,new Object[]{"java/lang/String"},0,null));
        lookup.add(new VarInsnNode(ALOAD,1));
        lookup.add(new InsnNode(ARETURN));
        lookup.add(slow);
        lookup.add(new FrameNode(F_CHOP,1,null,0,null));
        method.instructions.insert(lookup);
        method.maxLocals=Math.max(2,method.maxLocals);
        method.maxStack=Math.max(3,method.maxStack);
        var writer=new ClassWriter(reader,0);
        node.accept(writer);
        return writer.toByteArray();
    }
}

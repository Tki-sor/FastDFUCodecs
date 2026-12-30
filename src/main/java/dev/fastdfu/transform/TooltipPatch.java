package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** Reduce component registry walks during JEI indexing and normal hover events. */
public final class TooltipPatch {
    private TooltipPatch() {}
    private static final String COMPONENTS="hellfirepvp/astralsorcery/common/event/handler/TooltipEventHandler";
    private static final String DYNAMIC="hellfirepvp/astralsorcery/common/component/DynamicTooltipComponent";
    private static final String STACK="net/minecraft/world/item/ItemStack";
    private static final String REGISTRY="net/minecraft/core/Registry";
    private static final String MAP="net/minecraft/core/component/DataComponentMap";
    private static final String TYPE="net/minecraft/core/component/DataComponentType";
    private static final String PATCHED="net/minecraft/core/component/PatchedDataComponentMap";
    private static final String CONSUMER="java/util/function/Consumer";
    private static final String ITERATOR="java/util/Iterator";
    private static final String CHECK="(L"+STACK+";Ljava/lang/Iterable;)Z";
    private static final String SCAN="(L"+REGISTRY+";L"+CONSUMER+";L"+STACK+";)V";
    private static final int HELPER=ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC;

    private static final class ComponentPin {
        static final byte[] file=RadioPatch.verified(COMPONENTS,"eaaed9689b62de26c901e21924ba9d98ee37e3bdf9d10b8c003f9543ac95f731");
    }
    public static boolean componentsAvailable(){return ComponentPin.file!=null;}

    private static MethodNode method(ClassNode node,String name,String method,byte[] pin){
        if(pin==null || !name.equals(node.name) || node.version!=V21)throw new IllegalStateException("Unknown tooltip handler");
        var original=new ClassNode();
        new ClassReader(pin).accept(original,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        if(!Arrays.equals(RadioPatch.methods(node),RadioPatch.methods(original)))
            throw new IllegalStateException("Changed tooltip handler");
        return node.methods.stream().filter(m->m.name.equals(method)).findFirst().orElseThrow();
    }

    private static void stat(MethodNode m,String name) {
        m.visitFieldInsn(GETSTATIC,"dev/fastdfu/Stats",name,"Ldev/fastdfu/Stats;");
        m.visitMethodInsn(INVOKEVIRTUAL,"dev/fastdfu/Stats","hit","()V",false);
    }

    public static void applyComponents(ClassNode node){
        var tooltip=method(node,COMPONENTS,"addComponentTooltip",ComponentPin.file);
        var call=Arrays.stream(tooltip.instructions.toArray()).filter(i->i instanceof MethodInsnNode m
                && m.owner.equals(REGISTRY) && m.name.equals("forEach") && m.desc.equals("(L"+CONSUMER+";)V"))
                .findFirst().orElseThrow(()->new IllegalStateException("No tooltip iteration"));
        var has=hasDynamic();
        var scan=scan();
        tooltip.instructions.insertBefore(call,new VarInsnNode(ALOAD,0));
        tooltip.instructions.set(call,new MethodInsnNode(INVOKESTATIC,COMPONENTS,scan.name,SCAN,false));
        tooltip.maxStack=Math.max(tooltip.maxStack,3);
        node.methods.add(has);
        node.methods.add(scan);
    }

    // Only a negative filter. Any dynamic value still triggers the original registry
    // iteration, so callbacks can modify later components and retain registry order.
    private static MethodNode hasDynamic(){
        var m=new MethodNode(HELPER,"fastdfu$dynamic",CHECK,null,null);
        var again=new Label();
        var end=new Label();
        Object[] locals={STACK,"java/lang/Iterable",ITERATOR};
        m.visitCode();
        m.visitVarInsn(ALOAD,1);
        m.visitMethodInsn(INVOKEINTERFACE,"java/lang/Iterable","iterator","()Ljava/util/Iterator;",true);
        m.visitVarInsn(ASTORE,2);
        m.visitLabel(again);
        m.visitFrame(F_NEW,3,locals,0,null);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKEINTERFACE,ITERATOR,"hasNext","()Z",true);
        m.visitJumpInsn(IFEQ,end);
        m.visitVarInsn(ALOAD,0);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKEINTERFACE,ITERATOR,"next","()Ljava/lang/Object;",true);
        m.visitTypeInsn(CHECKCAST,TYPE);
        m.visitMethodInsn(INVOKEVIRTUAL,STACK,"get","(L"+TYPE+";)Ljava/lang/Object;",false);
        m.visitTypeInsn(INSTANCEOF,DYNAMIC);
        m.visitJumpInsn(IFEQ,again);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(end);
        m.visitFrame(F_NEW,3,locals,0,null);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(2,3);
        m.visitEnd();
        return m;
    }

    private static MethodNode scan(){
        var m=new MethodNode(HELPER,"fastdfu$scan",SCAN,null,null);
        var start=new Label();
        var guardEnd=new Label();
        var trouble=new Label();
        var positive=new Label();
        var checked=new Label();
        var skip=new Label();
        Object[] locals={REGISTRY,CONSUMER,STACK};
        m.visitCode();
        m.visitTryCatchBlock(start,guardEnd,trouble,"java/lang/RuntimeException");
        m.visitMethodInsn(INVOKESTATIC,"dev/fastdfu/ComponentTooltips","bypass","()Z",false);
        m.visitJumpInsn(IFNE,positive);
        m.visitLabel(start);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKEVIRTUAL,"java/lang/Object","getClass","()Ljava/lang/Class;",false);
        m.visitLdcInsn(Type.getObjectType(STACK));
        m.visitJumpInsn(IF_ACMPNE,positive);
        m.visitVarInsn(ALOAD,2);
        m.visitMethodInsn(INVOKEVIRTUAL,STACK,"getComponents","()L"+MAP+";",false);
        m.visitVarInsn(ASTORE,3);
        m.visitVarInsn(ALOAD,3);
        m.visitMethodInsn(INVOKEVIRTUAL,"java/lang/Object","getClass","()Ljava/lang/Class;",false);
        m.visitLdcInsn(Type.getObjectType(PATCHED));
        m.visitJumpInsn(IF_ACMPNE,positive);
        m.visitVarInsn(ALOAD,2);
        m.visitVarInsn(ALOAD,3);
        m.visitMethodInsn(INVOKEINTERFACE,MAP,"keySet","()Ljava/util/Set;",true);
        m.visitMethodInsn(INVOKESTATIC,COMPONENTS,"fastdfu$dynamic",CHECK,false);
        m.visitJumpInsn(IFNE,positive);
        m.visitLabel(guardEnd);
        m.visitFieldInsn(GETSTATIC,"dev/fastdfu/Options","VERIFY_TOOLTIPS","Z");
        m.visitJumpInsn(IFEQ,skip);
        m.visitVarInsn(ALOAD,2);
        m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKESTATIC,COMPONENTS,"fastdfu$dynamic",CHECK,false);
        m.visitJumpInsn(IFEQ,checked);
        m.visitMethodInsn(INVOKESTATIC,"dev/fastdfu/ComponentTooltips","mismatch","()V",false);
        m.visitJumpInsn(GOTO,positive);
        m.visitLabel(checked);
        m.visitFrame(F_NEW,3,locals,0,null);
        stat(m,"TOOLTIP_VERIFIED");
        m.visitLabel(skip);
        m.visitFrame(F_NEW,3,locals,0,null);
        stat(m,"TOOLTIP_SKIP");
        m.visitInsn(RETURN);
        m.visitLabel(trouble);
        m.visitFrame(F_NEW,3,locals,1,new Object[]{"java/lang/RuntimeException"});
        m.visitInsn(POP);
        m.visitLabel(positive);
        m.visitFrame(F_NEW,3,locals,0,null);
        stat(m,"TOOLTIP_ORIGINAL");
        m.visitVarInsn(ALOAD,0);
        m.visitVarInsn(ALOAD,1);
        m.visitMethodInsn(INVOKEINTERFACE,REGISTRY,"forEach","(L"+CONSUMER+";)V",true);
        m.visitInsn(RETURN);
        m.visitMaxs(2,4);
        m.visitEnd();
        return m;
    }
}

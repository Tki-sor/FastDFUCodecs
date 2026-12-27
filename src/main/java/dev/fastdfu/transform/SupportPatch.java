package dev.fastdfu.transform;

import org.objectweb.asm.Label;
import org.objectweb.asm.tree.*;
import java.util.Arrays;
import java.util.List;
import static org.objectweb.asm.Opcodes.*;

/** Specialize only the fixed CENTER and RIGID masks, never the general shape API. */
public final class SupportPatch {
    private static final String GRID = "dev/fastdfu/SupportGrid";
    private static final String GEO = "net/minecraft/world/phys/shapes/", MC = "net/minecraft/";
    private final boolean inter;
    private final String voxel, volume, shapes, op, block, face, mask, join;

    private SupportPatch(boolean inter) {
        this.inter = inter;
        voxel = name("VoxelShape", 265);
        volume = name("DiscreteVoxelShape", 251);
        shapes = name("Shapes", 259);
        op = name("BooleanOp", 247);
        block = inter ? MC+"class_2248" : MC+"world/level/block/Block";
        face = "L" + voxel + ";";
        mask = "L" + op + ";";
        join = "(" + face + face + mask + ")";
    }

    private String name(String type, int id) { return inter ? MC+"class_"+id : GEO+type; }
    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("Unsupported support geometry: " + reason);
    }

    public static void apply(ClassNode node) {
        check(node.methods.stream().noneMatch(m -> m.name.startsWith("fastdfu$")), "duplicate methods");
        var patch = new SupportPatch(node.name.startsWith(MC+"class_"));
        if (node.name.equals(patch.name("CubeVoxelShape",249))) patch.accessors(node, false);
        else if (node.name.equals(patch.name("SliceShape",263))) patch.accessors(node, true);
        else patch.support(node);
    }

    private static List<AbstractInsnNode> instructions(MethodNode m) {
        return Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
    }

    private static MethodNode method(ClassNode node, String name) {
        var found = node.methods.stream().filter(m -> m.name.equals(name)).toList();
        check(found.size() == 1 && found.getFirst().tryCatchBlocks.isEmpty(), node.name+"."+name);
        return found.getFirst();
    }

    private static boolean call(AbstractInsnNode n, int opcode, String owner, String name, String desc) {
        return n instanceof MethodInsnNode m && m.getOpcode() == opcode && owner.equals(m.owner)
                && name.equals(m.name) && desc.equals(m.desc);
    }

    private static boolean field(AbstractInsnNode n, int opcode, String owner, String name, String desc) {
        return n instanceof FieldInsnNode f && f.getOpcode() == opcode && owner.equals(f.owner)
                && name.equals(f.name) && desc.equals(f.desc);
    }

    private void accessors(ClassNode node, boolean slice) {
        String data = "L" + volume + ";", bits = inter ? "field_1401" : "shape";
        String base = inter ? "field_1397" : "delegate";
        check(node.superName.equals(voxel) && !node.interfaces.contains(GRID), "grid superclass");
        var coords = instructions(method(node, inter ? "method_1109" : "getCoords"));
        if (slice) {
            check(coords.size() == 11 && field(coords.get(7),GETFIELD,node.name,base,face)
                    && coords.get(9) instanceof MethodInsnNode m && m.owner.equals(voxel)
                    && m.name.equals(inter ? "method_1109" : "getCoords"), "slice coordinates");
        } else {
            check(coords.size() == 8 && coords.get(0) instanceof TypeInsnNode t && t.getOpcode()==NEW
                    && t.desc.equals(name("CubePointRange",246))
                    && field(coords.get(3),GETFIELD,node.name,bits,data), "uniform coordinates");
        }
        node.interfaces.add(GRID);
        for (String part : List.of("base","bits","x","y","z","full","empty")) {
            boolean full = part.equals("full"), object = part.equals("base") || part.equals("bits");
            String desc = full ? "(III)Z" : object ? "()Ljava/lang/Object;" : part.equals("empty") ? "()Z" : "()I";
            var m = new MethodNode(ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC, "fastdfu$"+part, desc, null, null);
            m.visitVarInsn(ALOAD,0);
            if (part.equals("base")) {
                if (slice) m.visitFieldInsn(GETFIELD,node.name,base,face);
            } else if (part.equals("empty")) {
                m.visitMethodInsn(INVOKEVIRTUAL,voxel,inter ? "method_1110" : "isEmpty","()Z",false);
            } else m.visitFieldInsn(GETFIELD,node.name,bits,data);
            if (!object && !part.equals("empty")) {
                if (full) for (int i = 1; i <= 3; i++) m.visitVarInsn(ILOAD,i);
                String getter = switch (part) {
                    case "x" -> inter ? "method_1050" : "getXSize";
                    case "y" -> inter ? "method_1047" : "getYSize";
                    case "z" -> inter ? "method_1048" : "getZSize";
                    default -> inter ? "method_1063" : "isFull";
                };
                m.visitMethodInsn(INVOKEVIRTUAL,volume,getter,desc,false);
            }
            m.visitInsn(object ? ARETURN : IRETURN);
            m.visitMaxs(full ? 4 : 1,full ? 4 : 1);
            node.methods.add(m);
        }
    }

    private void support(ClassNode node) {
        String parent = inter ? MC+"class_5431" : MC+"world/level/block/SupportType";
        boolean rigid = node.name.equals(parent+"$3");
        check((rigid || node.name.equals(parent+"$2")) && node.superName.equals(parent), node.name);
        String fieldName = inter ? (rigid ? "field_25829" : "field_25827")
                : (rigid ? "RIGID" : "CENTER")+"_SUPPORT_SHAPE";
        String cube = inter ? "method_1077" : "block";
        // Validate mask construction and the sole assignment. Versions use box or column.
        var init = instructions(method(node,"<init>"));
        boolean column = init.size() == (rigid ? 14 : 11);
        check(column || init.size() == (rigid ? 20 : 17), "mask constructor size " + init.size());
        int pos = column ? 5 : 8;
        if (rigid) check(call(init.get(pos++),INVOKESTATIC,shapes,cube,"()"+face), "outer cube");
        double[] dims = column ? (rigid ? new double[]{12,0,16} : new double[]{2,0,10})
                : (rigid ? new double[]{2,0,2,14,16,14} : new double[]{7,0,7,9,10,9});
        for (double dim : dims) {
            var value = init.get(pos++);
            check(dim == 0 ? value.getOpcode() == DCONST_0 : value instanceof LdcInsnNode c && Double.valueOf(dim).equals(c.cst),
                    "mask bounds");
        }
        check(call(init.get(pos++),INVOKESTATIC,block,inter ? "method_9541" : column ? "column" : "box",
                (column ? "(DDD)" : "(DDDDDD)")+face), "mask box");
        if (rigid) {
            check(field(init.get(pos++),GETSTATIC,op,inter ? "field_16886" : "ONLY_FIRST",mask)
                    && call(init.get(pos++),INVOKESTATIC,shapes,inter ? "method_1072" : "join",join+face),"rim");
        }
        check(field(init.get(pos++),PUTFIELD,node.name,fieldName,face) && init.get(pos).getOpcode()==RETURN,
                "fixed mask");
        var body = instructions(method(node,inter ? "method_30367" : "isSupporting"));
        check(body.size()==15 && body.get(3) instanceof MethodInsnNode getter
                && getter.name.equals(inter ? "method_26222" : "getBlockSupportShape")
                && body.get(5) instanceof MethodInsnNode side && side.owner.equals(voxel)
                && side.name.equals(inter ? "method_20538" : "getFaceShape")
                && field(body.get(7),GETFIELD,node.name,fieldName,face)
                && field(body.get(8),GETSTATIC,op,inter ? "field_16893" : "ONLY_SECOND",mask)
                && call(body.get(9),INVOKESTATIC,shapes,inter ? "method_1074" : "joinIsNotEmpty",join+"Z"), "mask query");
        var invoke = (MethodInsnNode) body.get(9);
        var m = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,"fastdfu$missing",invoke.desc,null,null);
        m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKESTATIC,shapes,cube,"()"+face,false);
        m.visitMethodInsn(INVOKESTATIC,shapes,inter ? "method_1073" : "empty","()"+face,false);
        m.visitInsn(rigid ? ICONST_1 : ICONST_0);
        m.visitMethodInsn(INVOKESTATIC,GRID,"missing","(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Z)I",true);
        m.visitInsn(DUP);
        var fallback = new Label();
        m.visitJumpInsn(IFLT, fallback);
        m.visitInsn(IRETURN);
        m.visitLabel(fallback);
        m.visitFrame(F_SAME1,0,null,1,new Object[]{INTEGER});
        m.visitInsn(POP);
        for (int i = 0; i < 3; i++) m.visitVarInsn(ALOAD,i);
        m.visitMethodInsn(INVOKESTATIC,invoke.owner,invoke.name,invoke.desc,false);
        m.visitInsn(IRETURN);
        m.visitMaxs(4,3);
        node.methods.add(m);
        invoke.owner = node.name;
        invoke.name = m.name;
    }
}

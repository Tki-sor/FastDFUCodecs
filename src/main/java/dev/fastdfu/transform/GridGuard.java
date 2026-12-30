package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Owned by the game-side Mixin plugin. Only valid for the same transform environment. */
public final class GridGuard {
    private static final String BASE="net/minecraft/world/phys/shapes/DiscreteVoxelShape";
    private static final String BITSET="net/minecraft/world/phys/shapes/BitSetDiscreteVoxelShape";
    private static final String MERGED="A5D42CCAE9C8297F24021491251658280C8C60DB8BAE3DE75670B506E95C27DC";
    private static final String CLIENT="97A7FF54940324C61E5B2912C6946A5DE1C1962C51B76C66D4912D2525D12FDC";
    private static final String ACCESSOR="malte0811/ferritecore/mixin/accessors/DiscreteVSAccess";
    private static final String FERRITE="D88928B548E14ACD0D187AF75286004D6A33863E5E74E38F065D154B1D2924A9";
    private volatile boolean valid;

    static byte[] pinned(){
        var raw=RadioPatch.verified(BASE,MERGED);
        return raw!=null ? raw : RadioPatch.verified(BASE,CLIENT);
    }
    private static boolean dimension(ClassNode node,String name){
        var fields=node.fields.stream().filter(f->name.equals(f.name)).toList();
        if(fields.size()!=1)return false;
        var field=fields.getFirst();
        return "I".equals(field.desc) && field.access==(ACC_PROTECTED|ACC_FINAL);
    }
    private static boolean target(String name){
        return switch(name){
            case "getXSize","getYSize","getZSize","getSize","isFullWide" -> true;
            default -> false;
        };
    }
    private static byte[] snapshot(ClassNode n){
        var subset=new ClassNode();
        n.methods.stream().filter(m->target(m.name)).sorted(java.util.Comparator.comparing(m->m.name+m.desc)).forEach(subset.methods::add);
        return RadioPatch.methods(subset);
    }
    public void observe(ClassNode node){
        valid=false;
        if(!BASE.equals(node.name)||node.version!=V21||!"java/lang/Object".equals(node.superName)||
                !dimension(node,"xSize")||!dimension(node,"ySize")||!dimension(node,"zSize"))return;
        byte[] reference=pinned();
        if(reference==null)return;
        var raw=new ClassNode();
        new ClassReader(reference).accept(raw,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        byte[] live=snapshot(node);
        valid=Arrays.equals(live,snapshot(raw)) || ferriteLayout(node,raw,live);
    }
    // FerriteCore 7.0.3 generates three direct getters. Build the exact alternate
    // fingerprint on the pinned reference only, never on the transforming class.
    private static boolean ferriteLayout(ClassNode node,ClassNode raw,byte[] live){
        if(!node.interfaces.contains(ACCESSOR)||RadioPatch.verified(ACCESSOR,FERRITE)==null)return false;
        int replaced=0;
        for(var m:raw.methods){
            String field=switch(m.name){
                case "getXSize" -> "xSize";
                case "getYSize" -> "ySize";
                case "getZSize" -> "zSize";
                default -> null;
            };
            if(field==null)continue;
            if(!"()I".equals(m.desc)||m.access!=ACC_PUBLIC||!m.tryCatchBlocks.isEmpty())return false;
            m.access=ACC_PUBLIC|ACC_SYNTHETIC;
            m.instructions.clear();
            m.instructions.add(new VarInsnNode(ALOAD,0));
            m.instructions.add(new FieldInsnNode(GETFIELD,BASE,field,"I"));
            m.instructions.add(new InsnNode(IRETURN));
            replaced++;
        }
        return replaced==3 && Arrays.equals(live,snapshot(raw));
    }
    // The normal JoinPatch fingerprint still verifies isFull, getIndex, join and lambdas.
    public boolean allow(ClassNode node){
        var fields=node.fields.stream().filter(f->"storage".equals(f.name)).toList();
        return valid&&BITSET.equals(node.name)&&BASE.equals(node.superName)
                &&fields.size()==1&&"Ljava/util/BitSet;".equals(fields.getFirst().desc)
                &&(fields.getFirst().access&(ACC_STATIC|ACC_VOLATILE|ACC_FINAL))==ACC_FINAL
                &&node.methods.stream().noneMatch(m->target(m.name))
                &&node.fields.stream().noneMatch(f->"xSize".equals(f.name)||"ySize".equals(f.name)||"zSize".equals(f.name));
    }
}

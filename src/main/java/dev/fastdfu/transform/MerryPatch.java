package dev.fastdfu.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

/** Only Merry Making 1.21.1-17. Each verified loop creates its own shapes before iteration. */
public final class MerryPatch {
    public static final String HELPER="com.mamailes.merrymaking.util.MMHShapes";
    private static final String PREFIX="com/mamailes/merrymaking/block/";
    private static final String BATCH="dev/fastdfu/ShapeBatch";
    private static final String SHAPE="net/minecraft/world/phys/shapes/VoxelShape";
    private static final String ITER="Ljava/util/Iterator;";
    private static final Map<String,String> PINS=Map.of(
        PREFIX+"mantel/MantelBlock","F51F1FD3840DF81AFF6718621CFCCC1ADFAC47CF7035FEC89071FD0E0113E28E",
        PREFIX+"deco/hanukkah/MenorahBlock","CC1D3206C099B46F0455222270ACAC6D7B9B388BEB6F751CCF99A6D23842A32A",
        PREFIX+"deco/kwanzaa/KinaraBlock","0A304182AB0E713DD7339A09763619483DDA97D36669EBF849B66959B9E3DBF2",
        PREFIX+"deco/kwanzaa/MkekaWithKinaraBlock","CA767C04D519F2DC7D22FB274667C697D6CC8FC685CFC38E9EF7AB8682484FFC");
    private static final boolean HELPER_OK=RadioPatch.verified(HELPER.replace('.','/'),
            "45A2D846C1B40FB2060C5EC883C4C9934553C55CC500369CDED90C0D6CD7EAC1")!=null;
    private MerryPatch() {}
    public static boolean available(String name) {
        String path=name.replace('.','/');
        return HELPER_OK && PINS.containsKey(path) && RadioPatch.verified(path,PINS.get(path))!=null;
    }

    private record Site(MethodNode method,VarInsnNode iterator,MethodInsnNode merger) {}
    private static Site locate(MethodNode method) {
        VarInsnNode iterator=null;
        MethodInsnNode merger=null;
        for (var ins:method.instructions) {
            if (!(ins instanceof MethodInsnNode call)) continue;
            if (call.owner.equals("com/google/common/collect/ImmutableList") && call.name.equals("iterator")
                    && call.getNext() instanceof VarInsnNode var && var.getOpcode()==ASTORE) {
                if (iterator!=null) throw new IllegalStateException("Ambiguous loop");
                iterator=var;
            }
            if (call.owner.equals(HELPER.replace('.','/')) && call.name.equals("combineShapes")
                    && call.desc.equals("(Ljava/util/Collection;)L"+SHAPE+";") && call.getOpcode()==INVOKESTATIC) {
                if (iterator==null || merger!=null) throw new IllegalStateException("Unexpected shape loop");
                merger=call;
            }
        }
        if (iterator==null || merger==null) throw new IllegalStateException("Missing shape loop");
        return new Site(method,iterator,merger);
    }

    public static void apply(ClassNode node) {
        if (!HELPER_OK || !PINS.containsKey(node.name)) throw new IllegalStateException("Unknown shape generator");
        byte[] bytes=RadioPatch.verified(node.name,PINS.get(node.name));
        if (bytes==null) throw new IllegalStateException("Changed shape generator");
        var reference=new ClassNode();
        new ClassReader(bytes).accept(reference,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        var selected=new ClassNode();
        for (MethodNode m:node.methods) {
            if (m.name.startsWith("generate") && m.name.endsWith("Shapes")
                    && m.desc.equals("(Lcom/google/common/collect/ImmutableList;)Lcom/google/common/collect/ImmutableMap;"))
                selected.methods.add(m);
        }
        reference.methods.removeIf(m->selected.methods.stream().noneMatch(x->m.name.equals(x.name)&&m.desc.equals(x.desc)));
        int expected=node.name.endsWith("/MantelBlock")?5:node.name.endsWith("/MenorahBlock")?10:8;
        if (selected.methods.size()!=expected || !Arrays.equals(RadioPatch.methods(reference),RadioPatch.methods(selected)))
            throw new IllegalStateException("Modified shape methods");
        var sites=selected.methods.stream().map(MerryPatch::locate).toList();
        for (Site site:sites) {
            var method=site.method;
            var call=site.merger;
            // The compiled loops already declare Iterator, never UnmodifiableIterator, at the back edge.
            method.instructions.insertBefore(site.iterator,new MethodInsnNode(INVOKESTATIC,BATCH,
                    "wrap","("+ITER+")"+ITER,false));
            InsnList code=new InsnList();
            code.add(new VarInsnNode(ALOAD,site.iterator.var));
            code.add(new LdcInsnNode(new Handle(H_INVOKESTATIC,call.owner,call.name,call.desc,false)));
            code.add(new MethodInsnNode(INVOKESTATIC,BATCH,"combine",
                    "(Ljava/util/Collection;"+ITER+"Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;",false));
            code.add(new TypeInsnNode(CHECKCAST,SHAPE));
            method.instructions.insertBefore(call,code);
            method.instructions.remove(call);
            method.maxStack+=2;
        }
    }
}

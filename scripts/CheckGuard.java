package dev.fastdfu.transform;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
public class CheckGuard {
    static void require(boolean ok){if(!ok)throw new AssertionError();}
    static ClassNode read(String name)throws Exception{
        var n=new ClassNode();
        new ClassReader("net.minecraft.world.phys.shapes."+name).accept(n,0);
        return n;
    }
    public static void main(String[] args)throws Exception{
        var guard=new GridGuard();
        var parent=read("DiscreteVoxelShape");
        var child=read("BitSetDiscreteVoxelShape");
        require(!guard.allow(child));guard.observe(parent);require(guard.allow(child));
        int checks=0;
        for(var m:parent.methods)if(java.util.Set.of("isFullWide","getXSize","getYSize","getZSize","getSize").contains(m.name)){
            var nop=new InsnNode(NOP);m.instructions.insert(nop);guard.observe(parent);require(!guard.allow(child));
            m.instructions.remove(nop);guard.observe(parent);require(guard.allow(child));
            child.methods.add(m);require(!guard.allow(child));child.methods.remove(m);checks+=2;
        }
        for(var field:parent.fields)if(field.name.endsWith("Size")){
            field.access^=ACC_FINAL;guard.observe(parent);require(!guard.allow(child));
            field.access^=ACC_FINAL;guard.observe(parent);require(guard.allow(child));
            child.fields.add(field);require(!guard.allow(child));child.fields.remove(field);checks+=2;
        }
        var bits=child.fields.stream().filter(f->"storage".equals(f.name)).findFirst().orElseThrow();
        for(int flag:new int[]{ACC_FINAL,ACC_STATIC,ACC_VOLATILE}){
            bits.access^=flag;require(!guard.allow(child));bits.access^=flag;checks++;
        }
        require(guard.allow(child));
        for(var probe:new GridGuard[]{guard,null,new GridGuard()}){
            var copy=read("BitSetDiscreteVoxelShape");
            var original=new ClassWriter(0);copy.accept(original);
            try{JoinPatch.apply(copy,probe);require(probe==guard);}
            catch(IllegalStateException changed){require(probe!=guard);}
            require(copy.methods.stream().anyMatch(m->m.name.equals("fastdfu$join"))==(probe==guard));
            var writer=new ClassWriter(0);copy.accept(writer);
            require(java.util.Arrays.equals(writer.toByteArray(),original.toByteArray())==(probe!=guard));
        }
        String accessor="malte0811/ferritecore/mixin/accessors/DiscreteVSAccess";
        boolean ferrite=Boolean.getBoolean("check.ferrite");
        var generated=read("DiscreteVoxelShape");
        generated.interfaces.add(accessor);
        var direct=new java.util.ArrayList<MethodNode>();
        for(var m:generated.methods)if(m.name.matches("get[XYZ]Size")){
            direct.add(m);
            m.access|=ACC_SYNTHETIC;
            m.instructions.clear();
            m.instructions.add(new VarInsnNode(ALOAD,0));
            m.instructions.add(new FieldInsnNode(GETFIELD,generated.name,
                    Character.toLowerCase(m.name.charAt(3))+"Size","I"));
            m.instructions.add(new InsnNode(IRETURN));
            guard.observe(generated);
            require(guard.allow(child)==(ferrite&&direct.size()==3));
        }
        require(direct.size()==3);
        for(var m:direct){
            var field=(FieldInsnNode)m.instructions.get(1);
            String original=field.name;
            field.name=original.equals("xSize")?"zSize":"xSize";
            guard.observe(generated);require(!guard.allow(child));field.name=original;
            m.access^=ACC_SYNTHETIC;guard.observe(generated);require(!guard.allow(child));m.access^=ACC_SYNTHETIC;
            var extra=new InsnNode(NOP);m.instructions.insert(extra);guard.observe(generated);require(!guard.allow(child));
            m.instructions.remove(extra);guard.observe(generated);require(guard.allow(child)==ferrite);
        }
        generated.interfaces.remove(accessor);guard.observe(generated);require(!guard.allow(child));
        System.out.printf("jdk=%d parent=accepted base_rejected=%d verified_direct=%s%n",
                Runtime.version().feature(),checks,ferrite);
    }
}

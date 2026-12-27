import dev.fastdfu.ShapeBatch;
import dev.fastdfu.transform.MerryPatch;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.lang.invoke.*;
import java.util.*;

/** Standalone ASM guards and missing-copy-helper fallback. Real shape results are checked by AtmMerryCheck. */
class CheckMerry {
    private static final String BASE="com.mamailes.merrymaking.block.";
    private static int calls;

    private static Object raw(Collection<?> inputs) {
        calls++;
        return new ArrayList<>(inputs);
    }

    private static ClassNode read(String target) throws Exception {
        var node=new ClassNode();
        try(var stream=CheckMerry.class.getClassLoader().getResourceAsStream(target.replace('.','/')+".class")) {
            new ClassReader(Objects.requireNonNull(stream)).accept(node,0);
        }
        return node;
    }
    private static int count(ClassNode node,String name) {
        int n=0;
        for (MethodNode method:node.methods) for (var op:method.instructions) {
            if(op instanceof MethodInsnNode call && call.owner.equals("dev/fastdfu/ShapeBatch") && call.name.equals(name))n++;
        }
        return n;
    }
    private static void reject(ClassNode node) {
        try {MerryPatch.apply(node);throw new AssertionError("Should reject "+node.name);}
        catch(IllegalStateException expected) {}
    }

    public static void main(String[] args)throws Throwable {
        int methods=0;
        for(var entry:Map.of("mantel.MantelBlock",5,"deco.hanukkah.MenorahBlock",10,
                "deco.kwanzaa.KinaraBlock",8,"deco.kwanzaa.MkekaWithKinaraBlock",8).entrySet()){
            String name=BASE+entry.getKey();
            if(!MerryPatch.available(name))throw new AssertionError("Unknown version");
            var actual=read(name);
            MerryPatch.apply(actual);
            for(String op:List.of("wrap","combine"))
                if(count(actual,op)!=entry.getValue())throw new AssertionError("Unverified loop "+op);
            methods+=entry.getValue();
            reject(actual);
            var changed=read(name);
            changed.methods.stream().filter(m->m.name.startsWith("generate")&&m.name.endsWith("Shapes"))
                    .findFirst().orElseThrow().instructions.insert(new InsnNode(Opcodes.NOP));
            reject(changed);
            if(count(changed,"wrap")!=0||count(changed,"combine")!=0)throw new AssertionError("partial patch");
        }
        if (MerryPatch.available(BASE+"UnknownBlock")) throw new AssertionError("Unknown block");
        // ArrayList is boot-loaded. There is no injected grid copier visible in that loader.
        var merge=MethodHandles.lookup().findStatic(CheckMerry.class,"raw",MethodType.methodType(Object.class,Collection.class));
        var source=List.of(1,2,3,4,5,6);
        var inputs=new ArrayList<>(List.of("a","b"));
        var iterator=ShapeBatch.wrap(source.iterator());
        Object last=null;
        while(iterator.hasNext()){
            if(!iterator.next().equals(source.get(calls)))throw new AssertionError("order");
            var result=ShapeBatch.combine(inputs,iterator,merge);
            if(!inputs.equals(result)||result==last)throw new AssertionError("fallback");
            last=result;
        }
        if(calls!=source.size())throw new AssertionError("skipped original");
        System.out.println("methods="+methods+" reject_changed=4 reject_duplicate=4 unknown_disabled=true fallback_calls="+calls);
    }
}

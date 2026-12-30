package net.minecraft.world.phys.shapes;

import com.sun.management.ThreadMXBean;
import dev.fastdfu.Stats;
import dev.fastdfu.transform.JoinPatch;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.core.Direction.Axis;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

/** Synthetic box unions in separate copies of the named Minecraft classes, one measuring thread.
 * No mods or loader initialization. Check full output grids outside the timed sections.
 * Run with JDK 21 using the PowerShell commands recorded alongside the results.
 */
class MeasureJoin {
    static final String TARGET = "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape";
    static URLClassLoader game(boolean patch) throws Exception {
        var files=System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls=new URL[files.length];
        for (int i=0;i<urls.length;i++) urls[i]=Path.of(files[i]).toUri().toURL();
        byte[] body=null;
        if(patch) {
            var node=new ClassNode();
            new ClassReader(TARGET).accept(node,0);
            var parent=new ClassNode();
            new ClassReader("net.minecraft.world.phys.shapes.DiscreteVoxelShape").accept(parent,0);
            // The historical benchmark runs the same source against old JARs.
            // Never retry a failed guard through the legacy path.
            Class<?> guardType;
            try { guardType=Class.forName("dev.fastdfu.transform.GridGuard"); }
            catch (ClassNotFoundException legacy) { guardType=null; }
            if(guardType==null){
                JoinPatch.class.getMethod("apply",ClassNode.class).invoke(null,node);
            }else{
                var guard=guardType.getConstructor().newInstance();
                guardType.getMethod("observe",ClassNode.class).invoke(guard,parent);
                JoinPatch.class.getMethod("apply",ClassNode.class,guardType).invoke(null,node,guard);
            }
            var out=new ClassWriter(0);
            node.accept(out);
            body=out.toByteArray();
        }
        byte[] replacement=body;
        return new URLClassLoader(urls,ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (replacement!=null && name.equals(TARGET))
                    return defineClass(name,replacement,0,replacement.length);
                return super.findClass(name);
            }
        };
    }

    static String[] test(ClassLoader game, int count) throws Exception {
        var thread=Thread.currentThread();
        var saved=thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(game);
            var c=Class.forName("net.minecraft.world.phys.shapes.BoxWork",true,game);
            var method=c.getDeclaredMethod("measure",int.class);
            method.setAccessible(true);
            return (String[]) method.invoke(null,count);
        } finally {thread.setContextClassLoader(saved);}
    }

    public static void main(String[] args) throws Exception {
        int targetMs=args.length==0?300:Integer.parseInt(args[0]);
        if(targetMs<1 || targetMs>500) throw new IllegalArgumentException("target ms out of range");
        try(var a=game(false);var b=game(true)) {
            for (int i=0;i<4;i++) { test(a,2); test(b,2); }
            long time=Long.parseLong(test(a,3)[0]);
            int reps=(int)Math.max(1,Math.min(50,targetMs*3_000_000L/Math.max(1,time)));
            String expected=null;
            System.out.println("round,order,mode,batches,joins,thread_cpu_ns,allocated_B,join_or,shape_sha256");
            for (int i=0;i<4;i++) for (int j=0;j<2;j++) {
                boolean patched=((i+j)&1)==1;
                var v=test(patched?b:a,reps);
                if(expected==null) expected=v[3];
                if(!v[3].equals(expected) || (Long.parseLong(v[2])>0)!=patched)
                    throw new AssertionError("Mismatched grid or missing fast-path hits");
                System.out.printf(Locale.ROOT,"%d,%d,%s,%d,%d,%s,%s,%s,%s%n",
                        i+1,j+1,patched?"join":"original",reps,8*19*reps,v[0],v[1],v[2],v[3]);
            }
        }
    }
}

class BoxWork {
    static final ThreadMXBean BEAN=(ThreadMXBean) ManagementFactory.getThreadMXBean();
    static final VoxelShape[][] BOXES=new VoxelShape[8][20];
    static final VoxelShape[] OUTPUT=new VoxelShape[BOXES.length];
    static volatile VoxelShape sink;
    static {
        Random r=new Random(23013);
        for(var row:BOXES) for(int i=0;i<row.length;i++) {
            int x=r.nextInt(22),y=r.nextInt(22),z=r.nextInt(22);
            row[i]=Shapes.box(x/32.,y/32.,z/32.,(x+2+r.nextInt(9))/32.,
                (y+2+r.nextInt(9))/32.,(z+2+r.nextInt(9))/32.);
        }
        if(!BEAN.isThreadCpuTimeEnabled()) BEAN.setThreadCpuTimeEnabled(true);
        if(!BEAN.isThreadAllocatedMemoryEnabled()) BEAN.setThreadAllocatedMemoryEnabled(true);
    }

    static void batch() {
        for (int i=0;i<BOXES.length;i++) {
            VoxelShape[] row=BOXES[i];
            VoxelShape v=row[0];
            for(int j=1;j<row.length;j++) v=Shapes.joinUnoptimized(v,row[j],BooleanOp.OR);
            OUTPUT[i]=v;
            sink=v;
        }
    }

    static String digest() throws Exception {
        var bytes=new ByteArrayOutputStream();
        var stream=new DataOutputStream(bytes);
        for(var v:OUTPUT) {
            var shape=v.shape;
            for(Axis axis:Axis.values()) {
                var coords=v.getCoords(axis);
                stream.writeInt(coords.size());
                for(int i=0;i<coords.size();i++) stream.writeDouble(coords.getDouble(i));
                stream.writeInt(shape.firstFull(axis));
                stream.writeInt(shape.lastFull(axis));
            }
            for(int x=0;x<shape.getXSize();x++)
                for(int y=0;y<shape.getYSize();y++)
                    for(int z=0;z<shape.getZSize();z++) stream.writeBoolean(shape.isFull(x,y,z));
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
    }

    static String[] measure(int count) throws Exception {
        long hits=Stats.JOIN_OR.count();
        long bytes=BEAN.getCurrentThreadAllocatedBytes();
        long start=BEAN.getCurrentThreadCpuTime();
        for(int round=0;round<count;round++) batch();
        long ns=BEAN.getCurrentThreadCpuTime()-start;
        long alloc=BEAN.getCurrentThreadAllocatedBytes()-bytes;
        return new String[]{""+ns,""+alloc,""+(Stats.JOIN_OR.count()-hits),digest()};
    }
}

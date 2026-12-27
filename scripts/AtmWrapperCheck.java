package fastdfuprobe.atm;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.*;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.model.BakedModelWrapper;

/**
 * Diagnostic after reaching the menu. Never call the dynamic map's get(), model
 * rendering methods, or wrapper constructors. Class chains do not prove visual equivalence.
 */
public final class AtmWrapperCheck {
    private static final String CT = "com.simibubi.create.foundation.block.connected.CTModel";
    private static final String PIPE = "com.simibubi.create.content.fluids.PipeAttachmentModel";
    private static final Comparator<ModelResourceLocation> ORDER =
            Comparator.comparing(ModelResourceLocation::id).thenComparing(ModelResourceLocation::variant);

    private static final class Digest {
        final MessageDigest digest;
        final DataOutputStream out;
        Digest() throws Exception {
            digest = MessageDigest.getInstance("SHA-256");
            out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        }
        void add(ModelResourceLocation key, String value) throws IOException {
            out.writeUTF(key.id().toString());
            out.writeUTF(key.variant());
            out.writeUTF(value);
        }
        String hex() { return HexFormat.of().formatHex(digest.digest()); }
    }

    private static String type(Object model) {
        if (model == null) return "<null>";
        String name = model.getClass().getName();
        int lambda = name.indexOf("$$Lambda");
        return lambda < 0 ? name : name.substring(0,lambda) + "$$Lambda";
    }

    // Compare the running builder with a separate rendering of the original product in
    // this JVM. The order of mod-supplied property values can differ between processes.
    private static String verifyOrder() throws Exception {
        var owner = Class.forName("org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder");
        var builder = owner.getConstructor().newInstance();
        var generate = owner.getMethod("generateForBlock", Set.class,
                net.minecraft.world.level.block.Block.class,ResourceLocation.class);
        var axes = owner.getDeclaredField("propertyToOptionStrings");
        if (!axes.trySetAccessible()) throw new IllegalAccessException(axes.getName());
        Map<?,?> options=(Map<?,?>)axes.get(builder);
        var field=Class.forName(owner.getName()+"$PropertyData").getDeclaredField("nameValuePairs");
        if (!field.trySetAccessible()) throw new IllegalAccessException(field.getName());
        long checked=0, mismatch=0;
        int blocks=0;
        for (var entry:BuiltInRegistries.BLOCK.entrySet()) {
            var id=entry.getKey().location();
            var block=entry.getValue();
            var actual=new LinkedHashSet<ModelResourceLocation>();
            generate.invoke(builder,actual,block,id);
            List<List<String>> lists=new ArrayList<>();
            for(var p:block.defaultBlockState().getValues().keySet()){
                @SuppressWarnings("unchecked")
                var pairs=(List<String>)field.get(options.get(p));
                lists.add(pairs);
            }
            var product=com.google.common.collect.Lists.cartesianProduct(lists);
            var iterator=actual.iterator();
            for(var row:product) {
                var expected=new ModelResourceLocation(id,String.join(",",row));
                if(!iterator.hasNext() || !expected.equals(iterator.next()))mismatch++;
                checked++;
            }
            if(iterator.hasNext())mismatch++;
            blocks++;
        }
        return " orderBlocks="+blocks+" orderChecks="+checked+" orderMismatches="+mismatch;
    }

    // After all correctness checks, replay the live block registry in a fresh builder
    // per pass. Include constructing and collecting keys, without touching the bakery.
    // First two passes warm up this harness. These are not independent JVM launches.
    private static String replay() throws Exception {
        var owner = Class.forName("org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder");
        var ctor = owner.getConstructor();
        var generate = owner.getMethod("generateForBlock", Set.class,
                net.minecraft.world.level.block.Block.class,ResourceLocation.class);
        var bean=ManagementFactory.getThreadMXBean();
        boolean cpu=bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();
        var memory=bean instanceof com.sun.management.ThreadMXBean m
                && m.isThreadAllocatedMemorySupported() && m.isThreadAllocatedMemoryEnabled() ? m : null;
        long count=0;
        StringJoiner wallUs=new StringJoiner(","), cpuUs=new StringJoiner(","), bytes=new StringJoiner(",");
        for (int pass=0;pass<7;pass++) {
            long n=0, mem=memory==null ? 0 : memory.getCurrentThreadAllocatedBytes();
            long used=cpu ? bean.getCurrentThreadCpuTime() : 0;
            long start=System.nanoTime();
            var builder=ctor.newInstance();
            for (var entry:BuiltInRegistries.BLOCK.entrySet()) {
                var block=entry.getValue();
                int states=block.getStateDefinition().getPossibleStates().size();
                var keys=new ObjectLinkedOpenHashSet<ModelResourceLocation>(states);
                generate.invoke(builder,keys,block,entry.getKey().location());
                if (keys.size()!=states) throw new IllegalStateException("Incomplete model replay");
                n+=keys.size();
            }
            long wall=System.nanoTime()-start;
            long elapsed=cpu ? bean.getCurrentThreadCpuTime()-used : -1;
            long allocated=memory==null ? -1 : memory.getCurrentThreadAllocatedBytes()-mem;
            if (pass>0 && count!=n) throw new IllegalStateException("Changed model count");
            count=n;
            wallUs.add(Long.toString(wall/1000));
            cpuUs.add(Long.toString(cpu ? elapsed/1000 : -1));
            bytes.add(Long.toString(allocated));
        }
        return " replayKeys="+count+" replayWarmups=2 wallUs="+wallUs+" cpuUs="+cpuUs+" bytes="+bytes;
    }

    private static String run() throws Exception {
        var manager = Minecraft.getInstance().getModelManager();
        var registry = manager.getModelBakery().getBakedTopLevelModels();
        if (!type(registry).equals("org.embeddedt.modernfix.util.DynamicOverridableMap"))
            throw new IllegalStateException("Expected ModernFix dynamic registry");
        Field overrides = registry.getClass().getDeclaredField("overrideMap");
        Field inner = BakedModelWrapper.class.getDeclaredField("originalModel");
        if (!overrides.trySetAccessible() || !inner.trySetAccessible())
            throw new IllegalAccessException("No access to materialized wrappers");
        var map = (Map<?,?>) overrides.get(registry);
        var id = ResourceLocation.fromNamespaceAndPath("create","encased_fluid_pipe");
        var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow();
        var expected = new TreeSet<ModelResourceLocation>(ORDER);
        var states = block.getStateDefinition().getPossibleStates();
        for (var state : states) expected.add(BlockModelShaper.stateToModelLocation(id,state));

        var observed = new HashMap<ModelResourceLocation,Object>();
        var other = new TreeMap<ModelResourceLocation,String>(ORDER);
        var classes = new TreeMap<String,Integer>();
        int duplicateKeys=0, extraPipeKeys=0;
        for (var item : map.entrySet()) {
            ModelResourceLocation key=(ModelResourceLocation)item.getKey();
            if (expected.contains(key)) {
                if (observed.containsKey(key)) duplicateKeys++;
                observed.put(key,item.getValue());
            } else {
                if (key.id().equals(id)) extraPipeKeys++;
                String outer=type(item.getValue());
                if (other.put(key,outer)!=null) duplicateKeys++;
                classes.merge(outer,1,Integer::sum);
            }
        }
        var raw = new Digest();
        var normalized = new Digest();
        var bases = new Digest();
        var remaining = new Digest();
        var histogram = new Digest();
        var baseTypes = new TreeMap<String,Integer>();
        int ctFirst=0, pipeFirst=0, noCT=0, noPipe=0, repeatedCT=0, repeatedPipe=0;
        int cycles=0, absentBase=0, missingTextureModel=0, unexpected=0;
        for (var key : expected) {
            if (!observed.containsKey(key)) continue;
            Object cursor=observed.get(key);
            var chain = new ArrayList<String>();
            var seen = new IdentityHashMap<Object,Boolean>();
            while (cursor instanceof BakedModelWrapper<?>) {
                if (seen.put(cursor,Boolean.TRUE)!=null) {
                    cycles++;
                    cursor=null;
                    break;
                }
                chain.add(type(cursor));
                cursor=inner.get(cursor);
            }
            if (cursor==null) absentBase++;
            else if (cursor==manager.getMissingModel()) missingTextureModel++;
            String base=type(cursor);
            baseTypes.merge(base,1,Integer::sum);
            bases.add(key,base);
            int ct=Collections.frequency(chain,CT), pipe=Collections.frequency(chain,PIPE);
            if (ct==0) noCT++;
            if (pipe==0) noPipe++;
            if (ct>1) repeatedCT++;
            if (pipe>1) repeatedPipe++;
            raw.add(key,String.join(">",chain)+">"+base);
            // Normalize only the two known, adjacent outer layers. Any other
            // differences remain visible both here and in the ordered digest.
            if (ct==1 && pipe==1 && chain.get(0).equals(CT) && chain.get(1).equals(PIPE)) {
                ctFirst++;
            } else if (ct==1 && pipe==1 && chain.get(0).equals(PIPE) && chain.get(1).equals(CT)) {
                pipeFirst++;
                Collections.swap(chain,0,1);
            } else unexpected++;
            normalized.add(key,String.join(">",chain)+">"+base);
        }
        for (var item:other.entrySet()) remaining.add(item.getKey(),item.getValue());
        for (var item:classes.entrySet()) {
            histogram.out.writeUTF(item.getKey());
            histogram.out.writeInt(item.getValue());
        }
        var types = new StringJoiner(",");
        baseTypes.forEach((name,count)->types.add(name+"*"+count));
        return "states="+states.size()+" expected="+expected.size()+" found="+observed.size()
                +" missingKeys="+(expected.size()-observed.size())+" duplicateKeys="+duplicateKeys
                +" duplicateStateKeys="+(states.size()-expected.size())+" extraPipeKeys="+extraPipeKeys
                +" ctOuter="+ctFirst+" pipeOuter="+pipeFirst+" noCT="+noCT+" noPipe="+noPipe
                +" repeatedCT="+repeatedCT+" repeatedPipe="+repeatedPipe+" unexpected="+unexpected
                +" cycles="+cycles+" nullBase="+absentBase+" missingModel="+missingTextureModel
                +" baseTypes="+types+" baseHash="+bases.hex()+" orderedChain="+raw.hex()
                +" normalizedChain="+normalized.hex()+" otherKeys="+other.size()
                +" otherClasses="+classes.size()+" otherHistogram="+histogram.hex()
                +" otherByKey="+remaining.hex();
    }

    public static String verify() {
        try { return run()+verifyOrder()+replay(); }
        catch (Exception e) { throw new IllegalStateException("ATM10 model wrapper check failed",e); }
    }
}

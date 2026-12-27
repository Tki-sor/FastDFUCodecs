package fastdfuprobe.atm;

import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.io.*;
import java.lang.reflect.*;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.*;
import java.nio.file.*;
import java.util.zip.GZIPOutputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.*;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;

/**
 * ATM10 diagnostic only. Run on the client thread after reaching the title screen.
 * The public dynamic map reports empty key sets and can bake on get(). Inspect only
 * already-materialized entries, then independently replay ModernFix's block key pass.
 */
public final class AtmModelCheck {
    private static final String BUILDER = "org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder";
    private static final String UTIL = "org.embeddedt.modernfix.util.";

    private static final class Digest {
        final MessageDigest md;
        final DataOutputStream stream;
        Digest() throws Exception {
            md = MessageDigest.getInstance("SHA-256");
            stream = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md));
        }
        byte[] bytes() { return md.digest(); }
        String hex() { return HexFormat.of().formatHex(bytes()); }
    }

    private static String type(Object value) {
        if (value == null) return "<null>";
        String name = value.getClass().getName();
        int lambda = name.indexOf("$$Lambda");
        return lambda < 0 ? name : name.substring(0, lambda) + "$$Lambda";
    }

    private static String registry(String name, Registry<?> registry) throws Exception {
        var ordered = new TreeMap<String,String>();
        for (var e : registry.entrySet()) {
            String key = e.getKey().location().toString();
            if (ordered.put(key,type(e.getValue())) != null) throw new IllegalStateException("Duplicate " + name + " ID");
        }
        if (ordered.size() != registry.size()) throw new IllegalStateException("Incomplete " + name + " registry");
        var hash = new Digest();
        for (var item : ordered.entrySet()) {
            hash.stream.writeUTF(item.getKey());
            hash.stream.writeUTF(item.getValue());
        }
        return name+"="+ordered.size()+" "+name+"Types="+hash.hex();
    }

    private static Object field(Class<?> owner, Object target, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        if (!field.trySetAccessible()) throw new IllegalAccessException(name);
        return field.get(target);
    }

    private static String snapshot(String label, Map<?,?> loaded, Set<?> restrict) throws Exception {
        // Iterating fastutil entries reads existing objects, with no dynamic lookups or LRU moves.
        var items = new TreeMap<ModelResourceLocation,String>(
                Comparator.comparing(ModelResourceLocation::id).thenComparing(ModelResourceLocation::variant));
        for (var e : loaded.entrySet()) {
            if (restrict != null && !restrict.contains(e.getKey())) continue;
            if (!(e.getKey() instanceof ModelResourceLocation id)) throw new IllegalStateException("Unexpected model key");
            if (items.put(id,type(e.getValue())) != null) throw new IllegalStateException("Duplicate baked model key");
        }
        var keys = new Digest();
        var types = new Digest();
        for (var item : items.entrySet()) {
            keys.stream.writeUTF(item.getKey().id().toString());
            keys.stream.writeUTF(item.getKey().variant());
            types.stream.writeUTF(item.getValue());
        }
        if (Boolean.getBoolean("atmtiming.modelInventory") && label.equals("overrides")) {
            try (var output=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                    Files.newOutputStream(Path.of("model-types.gz"), StandardOpenOption.CREATE_NEW))))) {
                output.writeInt(items.size());
                for (var item:items.entrySet()) {
                    output.writeUTF(item.getKey().id().toString());
                    output.writeUTF(item.getKey().variant());
                    output.writeUTF(item.getValue());
                }
            }
        }
        return label+"="+items.size()+" "+label+"Keys="+keys.hex()+" "+label+"Types="+types.hex();
    }

    private static String baked() throws Exception {
        ModelBakery bakery=Minecraft.getInstance().getModelManager().getModelBakery();
        var exposed=bakery.getBakedTopLevelModels();
        var backing=field(ModelBakery.class,bakery,"bakedTopLevelModels");
        if (!type(exposed).equals(UTIL+"DynamicOverridableMap") || !type(backing).equals(UTIL+"LRUMap"))
            throw new IllegalStateException("Unexpected dynamic bakery implementation");
        var overrides=(Map<?,?>)field(exposed.getClass(),exposed,"overrideMap");
        var permanent=(Set<?>)field(backing.getClass(),backing,"permanentEntries");
        return snapshot("overrides",overrides,null)+" permanentIds="+permanent.size()+" "
                +snapshot("permanent",(Map<?,?>)backing,permanent);
    }

    private static String variants() throws Exception {
        var klass=Class.forName(BUILDER);
        var builder=klass.getConstructor().newInstance();
        var generate=klass.getMethod("generateForBlock",Set.class,Block.class,ResourceLocation.class);
        var blocks=new TreeMap<String,byte[]>();
        var ordered=new TreeMap<String,byte[]>();
        var byKey=new Digest();
        var byOrder=new Digest();
        long states=0, generated=0;
        int differentCounts=0;
        // Keep the registry's iteration order for calls into a single live builder.
        // The output is grouped by ID before hashing to avoid inter-block order noise.
        for (var entry:BuiltInRegistries.BLOCK.entrySet()) {
            ResourceLocation id=entry.getKey().location();
            Block block=entry.getValue();
            int count=block.getStateDefinition().getPossibleStates().size();
            var keys=new ObjectLinkedOpenHashSet<ModelResourceLocation>(count);
            generate.invoke(builder,keys,block,id);
            if (count!=keys.size()) differentCounts++;
            states+=count;
            generated+=keys.size();
            var sorted=new String[keys.size()];
            int index=0;
            for (var key:keys) {
                if (!id.equals(key.id())) throw new IllegalStateException("Wrong block model ID");
                byOrder.stream.writeUTF(key.variant());
                sorted[index++]=key.variant();
            }
            Arrays.sort(sorted);
            for (var variant:sorted) byKey.stream.writeUTF(variant);
            blocks.put(id.toString(),byKey.bytes());
            ordered.put(id.toString(),byOrder.bytes());
        }
        if (blocks.size()!=BuiltInRegistries.BLOCK.size() || generated==0)
            throw new IllegalStateException("Incomplete generator replay");
        for (var e:blocks.entrySet()) {
            byKey.stream.writeUTF(e.getKey());
            byKey.stream.write(e.getValue());
            byOrder.stream.writeUTF(e.getKey());
            byOrder.stream.write(ordered.get(e.getKey()));
        }
        return "states="+states+" generated="+generated+" stateCountDifferences="+differentCounts
                +" generatedKeys="+byKey.hex()+" generatedOrder="+byOrder.hex();
    }

    /**
     * Dedicated post-timing check. Construct an extra ModernFix helper with an
     * empty delegate (no dynamic lookups), then repeat its key generation using
     * the original ordered set. Never call model bake event handlers.
     */
    public static String verifySet() {
        try {
            var helper=Class.forName("org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper");
            Object replay=helper.getConstructor(Map.class).newInstance(Map.of());
            var actual=(Set<?>)field(helper,replay,"topLevelModelLocations");
            var original=new ObjectLinkedOpenHashSet<ModelResourceLocation>(actual.size());
            var klass=Class.forName(BUILDER);
            var builder=klass.getConstructor().newInstance();
            var generate=klass.getMethod("generateForBlock",Set.class,Block.class,ResourceLocation.class);
            for (var e:BuiltInRegistries.BLOCK.entrySet())
                generate.invoke(builder,original,e.getValue(),e.getKey().location());
            for (var key:BuiltInRegistries.ITEM.keySet())
                original.add(new ModelResourceLocation(key,"inventory"));
            int registered=original.size();
            var converter=FileToIdConverter.json("models/item");
            var assets=converter.listMatchingResources(Minecraft.getInstance().getResourceManager());
            for (var key:assets.keySet()) original.add(ModelResourceLocation.inventory(converter.fileToId(key)));
            int missing=0, different=0, beforeAssets=0, index=0;
            var iter=actual.iterator();
            for (var key:original) {
                if (!actual.contains(key)) missing++;
                if (!iter.hasNext() || !key.equals(iter.next())) {
                    different++;
                    if (index<registered) beforeAssets++;
                }
                index++;
            }
            return "implementation="+type(actual)+" expected="+original.size()+" actual="+actual.size()
                    +" registered="+registered+" missing="+missing+" extra="+(actual.size()-original.size()+missing)
                    +" differentPositions="+different+" beforeAssets="+beforeAssets;
        } catch (Exception e) { throw new IllegalStateException("Unable to check ModernFix locations",e); }
    }

    public static String verify() {
        try {
            String models=baked();
            return registry("blocks",BuiltInRegistries.BLOCK)+" "+registry("items",BuiltInRegistries.ITEM)
                    +" "+variants()+" "+models;
        } catch (Exception e) {
            throw new IllegalStateException("ATM10 model diagnostic failed",e);
        }
    }
}

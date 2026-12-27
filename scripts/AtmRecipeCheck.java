package fastdfuprobe.atm;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Post-timing, read-only inspection for JEI 19.64.0.454 on NeoForge 1.21.1.
 * Read materialized RecipeMap entries, never request recipes, construct item
 * stacks, query a plugin/helper or call hashCode/toString on a mod's UID.
 * Only real Item -> RecipeHolder links participate in the per-type digests.
 */
public final class AtmRecipeCheck {
    private static final String JEI = "mezz.jei.";
    private static final String COLLECT = JEI+"library.recipes.collect.";
    private static final String MC = "net.minecraft.";
    private static final Map<String,String> SAMPLE = new TreeMap<>(Map.of(
            "minecraft:smelting","smelting", "minecraft:blasting","blasting",
            "minecraft:smoking","smoking", "minecraft:stonecutting","stonecutting",
            "minecraft:crafting","crafting", "farmersdelight:cutting","cutting",
            "farmersdelight:cooking","cooking", "create:crushing","crushing"));

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name,false,AtmRecipeCheck.class.getClassLoader());
    }

    private static Field field(String owner,String name) throws ReflectiveOperationException {
        Field f=type(owner).getDeclaredField(name);
        if (!f.trySetAccessible()) throw new IllegalAccessException(owner+"."+name);
        return f;
    }

    private static void put(MessageDigest digest,String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte)0); // separator not present in registry identifiers
    }

    private static final class Sample {
        private final MessageDigest ids=MessageDigest.getInstance("SHA-256");
        private final MessageDigest index=MessageDigest.getInstance("SHA-256");
        private int records;
        private long links;
        Sample() throws NoSuchAlgorithmException {}
        void report(StringBuilder out,String name) {
            out.append(' ').append(name).append("Recipes=").append(records);
            out.append(' ').append(name).append("Ids=").append(HexFormat.of().formatHex(ids.digest()));
            out.append(' ').append(name).append("Links=").append(links);
            out.append(' ').append(name).append("Index=").append(HexFormat.of().formatHex(index.digest()));
        }
    }

    private static final class Inventory {
        final Field categoryId=field(JEI+"api.recipe.RecipeType","uid");
        final Field dataRecipes=field(COLLECT+"RecipeTypeData","recipes");
        final Field recipeTable=field(COLLECT+"RecipeMap","recipeTable");
        final Field categoryIndex=field(COLLECT+"RecipeMap","ingredientUidToCategoryMap");
        final Field tableMap=field(COLLECT+"RecipeIngredientTable","map");
        final Field byIngredient=field(COLLECT+"IngredientToRecipesMap","recipes");
        final Field indexRows=field(COLLECT+"IngredientUidIndex","rows");
        final Field exact=field(COLLECT+"MatchBuckets","exact");
        final Field holderId=field(MC+"world.item.crafting.RecipeHolder","id");
        final Field itemHolder=field(MC+"world.item.Item","builtInRegistryHolder");
        final Field itemKey=field(MC+"core.Holder$Reference","key");
        final Field itemLocation=field(MC+"resources.ResourceKey","location");
        final Field namespace=field(MC+"resources.ResourceLocation","namespace");
        final Field path=field(MC+"resources.ResourceLocation","path");
        final Object vanilla=field(JEI+"api.constants.VanillaTypes","ITEM_STACK").get(null);
        final Map<String,Sample> samples=new TreeMap<>();
        long recipes, holders, rows, keys, links, categoryKeys, categoryLinks, empty, sawmill;

        Inventory() throws ReflectiveOperationException, NoSuchAlgorithmException {
            for (String id:SAMPLE.keySet()) samples.put(id,new Sample());
        }

        String id(Object location) throws IllegalAccessException {
            return (String)namespace.get(location)+":"+path.get(location);
        }

        String item(Object uid) throws IllegalAccessException {
            if (!itemHolder.getDeclaringClass().isInstance(uid)) return null;
            Object holder=itemHolder.get(uid);
            Object key=holder==null ? null : itemKey.get(holder);
            return key==null ? null : id(itemLocation.get(key));
        }

        void inspectRecipes(Map<?,?> data) throws IllegalAccessException {
            for (var entry:data.entrySet()) {
                String type=id(categoryId.get(entry.getKey()));
                Sample sample=samples.get(type);
                var values=(List<?>)dataRecipes.get(entry.getValue());
                recipes+=values.size();
                if(type.startsWith("sawmill:"))sawmill+=values.size();
                var ids=new ArrayList<String>();
                for(Object value:values) {
                    if(!holderId.getDeclaringClass().isInstance(value))continue;
                    holders++;
                    if(sample!=null)ids.add(id(holderId.get(value)));
                }
                if(sample!=null){
                    sample.records+=ids.size();
                    Collections.sort(ids);
                    for (String key:ids) put(sample.ids,key);
                }
            }
        }

        void inspectRole(String role,Object map) throws IllegalAccessException {
            var categories=(Map<?,?>)indexRows.get(categoryIndex.get(map));
            for(Object byUid:categories.values()) {
                for(Object bucket:((Map<?,?>)byUid).values()) {
                    var set=(Set<?>)exact.get(bucket);
                    categoryKeys++;
                    if(set==null || set.isEmpty())empty++;
                    else categoryLinks+=set.size();
                }
            }
            var table=(Map<?,?>)tableMap.get(recipeTable.get(map));
            for (var entry:table.entrySet()) {
                Sample sample=samples.get(id(categoryId.get(entry.getKey())));
                var kinds=(Map<?,?>)indexRows.get(byIngredient.get(entry.getValue()));
                rows+=kinds.size();
                for(var kind:kinds.entrySet()) {
                    boolean selected=sample!=null && kind.getKey()==vanilla;
                    var byUid=(Map<?,?>)kind.getValue();
                    keys+=byUid.size();
                    // Keep at most one small digest per item and one recipe list
                    // at a time, even if a single type has millions of links.
                    Map<String,byte[]> items=selected ? new TreeMap<>() : null;
                    MessageDigest digest=selected ? newDigest() : null;
                    for(var key:byUid.entrySet()) {
                        var list=(List<?>)exact.get(key.getValue());
                        if(list==null || list.isEmpty()) { empty++; continue; }
                        links+=list.size();
                        if(!selected) continue;
                        String item=item(key.getKey());
                        if(item==null)continue;
                        var ids=new ArrayList<String>(list.size());
                        for(Object value:list)
                            if(holderId.getDeclaringClass().isInstance(value))ids.add(id(holderId.get(value)));
                        if(ids.isEmpty())continue;
                        sample.links+=ids.size();
                        Collections.sort(ids);
                        for(String recipe:ids)put(digest,recipe);
                        if(items.put(item,digest.digest())!=null)throw new IllegalStateException("Duplicate item ID");
                    }
                    if(selected) for(var e:items.entrySet()){
                        put(sample.index,role);
                        put(sample.index,e.getKey());
                        sample.index.update(e.getValue());
                    }
                }
            }
        }

        private static MessageDigest newDigest() {
            try {return MessageDigest.getInstance("SHA-256");}
            catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        }

        String run() throws ReflectiveOperationException {
            Object runtime=((Optional<?>)type(JEI+"common.Internal").getMethod("getOptionalJeiRuntime")
                    .invoke(null)).orElseThrow();
            Object manager=field(JEI+"library.runtime.JeiRuntime","recipeManager").get(runtime);
            Object internal=field(JEI+"library.recipes.RecipeManager","internal").get(manager);
            String name=JEI+"library.recipes.RecipeManagerInternal";
            Object typeData=field(name,"recipeTypeDataMap").get(internal);
            var data=(Map<?,?>)field(COLLECT+"RecipeTypeDataMap","uidMap").get(typeData);
            inspectRecipes(data);
            var roles=(EnumMap<?,?>)field(name,"recipeMaps").get(internal);
            for(var role:roles.entrySet())inspectRole(role.getKey().name(),role.getValue());
            if(roles.isEmpty() || holders==0 || links==0 || samples.get("minecraft:smelting").links==0)
                throw new IllegalStateException("No JEI index sample");
            var result=new StringBuilder("types="+data.size()+" recipes="+recipes+" holders="+holders
                    +" sawmill="+sawmill+" roles="+roles.size()+" rows="+rows+" keys="+keys+" links="+links
                    +" categoryKeys="+categoryKeys+" categoryLinks="+categoryLinks+" empty="+empty);
            for(var e:SAMPLE.entrySet())samples.get(e.getKey()).report(result,e.getValue());
            return result.toString();
        }
    }

    public static String verify() {
        try { return new Inventory().run(); }
        catch (ReflectiveOperationException | NoSuchAlgorithmException | RuntimeException | LinkageError problem) {
            throw new IllegalStateException("Unable to inspect JEI recipe tables", problem);
        }
    }
}

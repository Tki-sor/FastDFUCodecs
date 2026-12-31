package dev.fastdfu.transform;

import dev.fastdfu.Options;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.IOException;
import java.util.*;

public final class Plugin implements IMixinConfigPlugin {
    private static final String RESOURCE = "net.minecraft.server.packs.resources.Resource";
    private static final String REGISTRY = "net.minecraft.resources.RegistryDataLoader";
    private static final String SCAN = "net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener";
    private static final String TAGS = "net.minecraft.tags.TagLoader";
    private static final String BITSET = "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape";
    private static final String DATAFIXERS = "net.minecraft.util.datafix.DataFixers";
    private static final String WEB = "com.teamresourceful.resourcefullib.common.utils.WebUtils";
    private Map<String, String> fingerprints;
    private Patch patch;
    private boolean gameSide;
    private boolean emptyRestore = Options.EMPTY_RESTORE;
    private final Map<String,String> hooks = new TreeMap<>();
    private final SlotTagPatch slots = new SlotTagPatch();
    private final GridGuard grid = new GridGuard();
    private final FettlePatch fettle = new FettlePatch();

    @Override public void onLoad(String pkg) {
        if (!Options.ENABLED) return;
        try {
            gameSide = Plugin.class.getClassLoader().getResource("fastdfucodecs/game-side") != null;
            var targets = new Properties();
            try (var in = Plugin.class.getClassLoader().getResourceAsStream("fastdfucodecs/targets.properties")) {
                if (in == null) throw new IOException("Missing game target list");
                targets.load(in);
            }
            for (var key : targets.stringPropertyNames()) {
                if ((Options.JSON && key.startsWith("Json")) || (Options.SUPPORT && key.startsWith("Support"))
                        || (Options.CRITERIA && key.startsWith("Criteria"))
                        || (gameSide && Options.JOIN && key.equals("JoinAnchor"))
                        || (gameSide && Options.JOIN && key.equals("GridLayoutAnchor"))
                        || (gameSide && Options.INVENTORY_PARTS && key.equals("InventoryPartsAnchor") && InventoryPatch.available())
                        || (gameSide && Options.MENU_COPIES && key.equals("MenuCopyAnchor") && MenuCopyPatch.available())
                        || (gameSide && key.equals("EmptyMapAnchor") && EmptyMapPatch.available())
                        || (gameSide && Options.EMPTY_GEMS && key.equals("EmptyGemsAnchor") && EmptyGemsPatch.available())
                        || (gameSide && Options.RECIPE_ARENA && FettlePatch.supports(key,targets.getProperty(key)))
                        || (gameSide && Options.BOOTSTRAP_PRIORITY && key.equals("BootstrapAnchor")
                            && DATAFIXERS.equals(targets.getProperty(key)))
                        || (gameSide && Options.MERRY && key.startsWith("Merry") && MerryPatch.available(targets.getProperty(key)))
                        || (gameSide && Options.IRIS_PATH && key.equals("IrisPathAnchor") && PathPatch.available())
                        || (gameSide && key.equals("RuleWriteAnchor") &&
                            "net.minecraft.world.level.GameRules".equals(targets.getProperty(key)) && RuleWritePatch.available())
                        || (gameSide && Options.PACK_PATHS && key.equals("PackPathAnchor") &&
                            "net.minecraft.server.packs.PathPackResources".equals(targets.getProperty(key)))
                        || (gameSide && Options.MODELS && key.equals("ModelLocationsAnchor") && ModelPatch.available())
                        || (gameSide && Options.MODEL_SET && key.equals("ModelSetAnchor") && ModelSetPatch.available())
                        || (gameSide && Options.MIP_COLORS && key.equals("MipColorsAnchor") && MipPatch.available())
                        || (gameSide && Options.JEI_RECIPES && key.equals("JeiRecipeAnchor") && JeiRecipePatch.available())
                        || (gameSide && Options.JEI_FILTER && key.equals("JeiFilterAnchor") && JeiFilterPatch.available())
                        || (gameSide && Options.SLOT_TAGS && SlotTagPatch.supports(key,targets.getProperty(key)))
                        || (gameSide && Options.COMPONENT_TOOLTIPS && key.equals("ComponentTooltipsAnchor") && TooltipPatch.componentsAvailable())
                        || (gameSide && Options.FACTORIES && key.startsWith("Registry") && FactoryPatch.available(targets.getProperty(key)))
                        || (gameSide && Options.STATIONS && key.equals("StationsAnchor") && RadioPatch.available()))
                    hooks.put(targets.getProperty(key), key);
            }
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] adapter=" + (gameSide ? "game" : "DFU"));
            if (Options.PLAN || Options.MERGE || Options.CRITERIA) fingerprints = Patch.fingerprints();
        } catch (IOException e) {
            rejectDfu(e);
        }
    }

    private void rejectDfu(Exception e) {
        fingerprints = null;
        patch = null;
        hooks.values().remove("CriteriaAnchor");
        hooks.values().remove("CriteriaInterAnchor");
        if (Options.STRICT) throw new IllegalStateException(e);
        System.err.println("[fastdfucodecs] bypass DFU and criteria " + e);
    }

    @Override public List<String> getMixins() {
        // Mixin 0.8.7 calls acceptTargets before it requests plugin mixins. A
        // conflicting pack need not open any DFU class files just to decline them.
        if (fingerprints != null && patch == null) {
            try {
                patch = new Patch(gameSide, fingerprints);
            } catch (IOException e) {
                rejectDfu(e);
            }
        }
        var result = new ArrayList<String>(hooks.values());
        if (patch != null && (Options.PLAN || Options.MERGE)) {
            result.addAll(gameSide ? List.of("IntAnchor","FloatAnchor") : patch.anchors().values());
        }
        return result;
    }
    @Override public void postApply(String name, ClassNode target, String mixin, IMixinInfo info) {
        String hook = hooks.get(name);
        if (mixin.contains(".Json") || mixin.contains(".Support") || mixin.contains(".Criteria")
                || mixin.endsWith(".JoinAnchor") || mixin.endsWith(".StationsAnchor")
                || mixin.endsWith(".GridLayoutAnchor")
                || mixin.endsWith(".BootstrapAnchor")
                || mixin.endsWith(".InventoryPartsAnchor") || mixin.endsWith(".MenuCopyAnchor") || mixin.endsWith(".EmptyMapAnchor")
                || mixin.contains(".Merry") || mixin.endsWith(".IrisPathAnchor")
                || mixin.endsWith(".RuleWriteAnchor") || mixin.endsWith(".PackPathAnchor")
                || mixin.contains(".Registry") || mixin.endsWith(".ModelLocationsAnchor")
                || mixin.endsWith(".ModelSetAnchor") || mixin.endsWith(".MipColorsAnchor")
                || mixin.endsWith(".SlotTagsAnchor") || mixin.endsWith(".ComponentTooltipsAnchor")
                || mixin.endsWith(".EmptyGemsAnchor")
                || mixin.endsWith(".FettleIndexAnchor") || mixin.endsWith(".FettleTypeAnchor")
                || mixin.endsWith(".SlotTagKeyAnchor") || mixin.endsWith(".SlotItemTagsAnchor")
                || mixin.endsWith(".JeiFilterAnchor") || mixin.endsWith(".JeiRecipeAnchor")) {
            if (hook == null || !mixin.endsWith("." + hook)) return;
            try {
                if (hook.startsWith("Json")) JsonPatch.apply(target);
                else if (hook.startsWith("Support")) SupportPatch.apply(target);
                else if (hook.equals("GridLayoutAnchor")) { grid.observe(target); return; }
                else if (hook.equals("JoinAnchor")) JoinPatch.apply(target,grid);
                else if (hook.equals("BootstrapAnchor")) BootstrapPatch.apply(target);
                else if (hook.equals("InventoryPartsAnchor")) InventoryPatch.apply(target);
                else if (hook.equals("MenuCopyAnchor")) MenuCopyPatch.apply(target);
                else if (hook.equals("EmptyMapAnchor")) EmptyMapPatch.apply(target,emptyRestore);
                else if (hook.equals("EmptyGemsAnchor")) EmptyGemsPatch.apply(target);
                else if (hook.equals("FettleIndexAnchor")) { fettle.outer(target); return; }
                else if (hook.equals("FettleTypeAnchor")) fettle.apply(target);
                else if (hook.equals("StationsAnchor")) RadioPatch.apply(target);
                else if (hook.equals("IrisPathAnchor")) PathPatch.apply(target);
                else if (hook.equals("RuleWriteAnchor")) RuleWritePatch.apply(target);
                else if (hook.equals("PackPathAnchor")) PackPathPatch.apply(target);
                else if (hook.equals("ModelLocationsAnchor")) ModelPatch.apply(target);
                else if (hook.equals("ModelSetAnchor")) ModelSetPatch.apply(target);
                else if (hook.equals("MipColorsAnchor")) MipPatch.apply(target);
                else if (hook.equals("JeiRecipeAnchor")) JeiRecipePatch.apply(target);
                else if (hook.equals("JeiFilterAnchor")) JeiFilterPatch.apply(target);
                else if (hook.equals("SlotTagKeyAnchor")) { slots.tagKey(target); return; }
                else if (hook.equals("SlotItemTagsAnchor")) { slots.itemTags(target); return; }
                else if (hook.equals("SlotTagsAnchor")) slots.apply(target);
                else if (hook.equals("ComponentTooltipsAnchor")) TooltipPatch.applyComponents(target);
                else if (hook.startsWith("Registry")) {
                    int sites = FactoryPatch.apply(target);
                    if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] registry sites=" + sites + " " + name);
                }
                else if (hook.startsWith("Merry")) MerryPatch.apply(target);
                else CriterionPatch.apply(target);
                if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] transformed " + name);
            } catch (IllegalStateException changed) {
                if (Options.STRICT) throw changed;
                System.err.println("[fastdfucodecs] bypass " + name + " " + changed.getMessage());
            }
            return;
        }
        if (patch == null) return;
        try {
            if (gameSide) GamePatch.apply(target);
            else patch.apply(target);
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] transformed " + name);
        } catch (IllegalStateException conflict) {
            rejectDfu(conflict);
        }
    }
    @Override public boolean shouldApplyMixin(String target, String mixin) {
        String hook = hooks.get(target);
        if (hook != null) return mixin.endsWith("." + hook);
        return patch != null && (Options.PLAN || Options.MERGE)
                && (mixin.endsWith(".IntAnchor") || mixin.endsWith(".FloatAnchor")
                || mixin.endsWith(".DecodeAnchor") || mixin.endsWith(".FactoryAnchor")
                || mixin.endsWith(".FieldAnchor") || mixin.endsWith(".ApplyAnchor"));
    }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> own, Set<String> other) {
        if (fingerprints == null && hooks.isEmpty()) return;
        // Only NeoForge 1.21.1 has the named registry reader and the game-side adapter.
        // Other mixins can target unrelated methods on the same three consumers.
        // JsonPatch still verifies all reader calls in postApply, after mixin injection.
        boolean checkReaders = !Options.STRICT && gameSide
                && "JsonRegistryAnchor".equals(hooks.get(REGISTRY))
                && "JsonScanAnchor".equals(hooks.get(SCAN)) && "JsonTagAnchor".equals(hooks.get(TAGS))
                && "JsonResourceAnchor".equals(hooks.get(RESOURCE));
        if (checkReaders && other.contains(RESOURCE)) {
            // Never install a reader bridge without an uncontested source.
            hooks.remove(REGISTRY);
            hooks.remove(SCAN);
            hooks.remove(TAGS);
            checkReaders = false;
        }
        if (other.contains(WEB)) hooks.values().remove("StationsAnchor");
        // A class resource still has its original bytes if another Mixin
        // changes the library implementation after our resource checks.
        if (hooks.containsValue("MenuCopyAnchor") || hooks.containsValue("InventoryPartsAnchor")
                || hooks.containsValue("EmptyMapAnchor")) {
            for (String name : other) switch (name.replace('/', '.')) {
                case "com.google.common.base.Suppliers", "com.google.common.base.Suppliers$NonSerializableMemoizingSupplier"
                        -> hooks.values().remove("MenuCopyAnchor");
                case "com.google.common.collect.RegularImmutableList", "com.google.common.collect.ImmutableList"
                        -> hooks.values().remove("InventoryPartsAnchor");
                case "it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap",
                     "it.unimi.dsi.fastutil.objects.Reference2ObjectMaps",
                     "it.unimi.dsi.fastutil.objects.Reference2ObjectMaps$EmptyMap",
                     "it.unimi.dsi.fastutil.objects.Reference2ObjectFunctions$EmptyFunction",
                     "it.unimi.dsi.fastutil.objects.ObjectArrays" -> hooks.values().remove("EmptyMapAnchor");
            }
        }
        if (gameSide && emptyRestore && hooks.containsValue("EmptyMapAnchor")
                && other.stream().anyMatch(EmptyRestorePatch::conflicts)) emptyRestore = false;
        if (other.contains("net.caffeinemc.mods.sodium.client.util.color.ColorSRGB")
                || other.contains("net.minecraft.util.FastColor$ABGR32")) hooks.values().remove("MipColorsAnchor");
        if (other.stream().anyMatch(n -> n.startsWith("org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper$")
                || n.equals("org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder")))
            hooks.values().remove("ModelSetAnchor");
        if (other.contains("mezz.jei.library.recipes.collect.IngredientUidIndex")
                || other.contains("mezz.jei.library.recipes.collect.MatchBuckets")) hooks.values().remove("JeiRecipeAnchor");
        if (other.stream().anyMatch(n -> n.startsWith("net.mezzdev.config."))) hooks.values().remove("JeiFilterAnchor");
        if (other.contains("net.minecraft.tags.ItemTags") || (Options.STRICT && other.contains("net.minecraft.tags.TagKey")))
            hooks.values().removeIf(SlotTagPatch::anchor);
        if (other.contains(MerryPatch.HELPER)) hooks.values().removeIf(k -> k.startsWith("Merry"));
        if (other.contains("com.tkisor.fettle.recipe.RecipeIndex") || other.contains("com.tkisor.fettle.recipe.RecipeIndex$TypeIndex"))
            hooks.values().removeIf(FettlePatch::anchor);
        if (gameSide && Options.FACTORIES && other.stream().anyMatch(StarlightFactory::conflicts))
            hooks.keySet().removeIf(StarlightFactory::dotted);
        if (gameSide && Options.FACTORIES && other.stream().anyMatch(ResourcefulFactory::conflicts))
            hooks.keySet().removeIf(ResourcefulFactory::dotted);
        for (String target : other) {
            if (!Options.STRICT && "IrisPathAnchor".equals(hooks.get(target))) continue;
            // The complete register method and its map construction are checked after other mixins.
            if (!Options.STRICT && "RuleWriteAnchor".equals(hooks.get(target))) continue;
            // FancyMenu wraps listResources. Check only our path callback and its field in postApply.
            if (!Options.STRICT && "PackPathAnchor".equals(hooks.get(target))) continue;
            // Check the actual lookup, private copy consumers and ownership path in postApply.
            if (!Options.STRICT && ("InventoryPartsAnchor".equals(hooks.get(target))
                    || "MenuCopyAnchor".equals(hooks.get(target)) || "EmptyMapAnchor".equals(hooks.get(target)))) continue;
            if (!Options.STRICT && ("SlotTagKeyAnchor".equals(hooks.get(target)) ||
                    "SlotTagsAnchor".equals(hooks.get(target)))) continue;
            // The method is supplied by Sodium itself. MipPatch checks its merged body.
            if (!Options.STRICT && "MipColorsAnchor".equals(hooks.get(target))) continue;
            // ModernFix and CC:Tweaked target other methods. Require the full
            // vanilla optimize(Set) body in postApply, even with those present.
            if (!Options.STRICT && DATAFIXERS.equals(target)
                    && "BootstrapAnchor".equals(hooks.get(target))) continue;
            // Known Lithium and FerriteCore accessors are harmless. JoinPatch checks the
            // exact live method bodies and captured lambda targets before adding its branch.
            if (!Options.STRICT && target.equals(BITSET) && "JoinAnchor".equals(hooks.get(target))) continue;
            if (!Options.STRICT && "GridLayoutAnchor".equals(hooks.get(target))) continue;
            if (checkReaders && (target.equals(REGISTRY) || target.equals(SCAN) || target.equals(TAGS))) continue;
            if (hooks.remove(target) != null) {
                if (Options.STRICT) throw new IllegalStateException("Overlapping Mixin target " + target);
                System.err.println("[fastdfucodecs] bypass overlapping target " + target);
            }
            // Original resource hashes cannot establish the semantics of another mod's edits.
            if (fingerprints != null && (fingerprints.containsKey(target.replace('/', '.'))
                    || (gameSide && target.startsWith("net.minecraft.util.valueproviders.ClampedNormal")))) {
                rejectDfu(new IllegalStateException("Overlapping Mixin target " + target));
            }
        }
    }
}

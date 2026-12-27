package dev.fastdfu;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.function.Function;

/** Reuse vanilla's xmap wrapper for two singleton triggers. Never cache decoded values. */
public final class CriterionCodecs {
    private static final String ADV = "net.minecraft.advancements.";
    private static final String TRIGGERS = ADV + "triggers.";
    private static final Slot SKIP = new Slot(null, null, null);
    private static final ClassValue<Slot> SLOTS = new ClassValue<>() {
        @Override protected Slot computeValue(Class<?> type) {
            if (type.getClassLoader() != CriterionCodecs.class.getClassLoader()) return SKIP;
            try {
                return switch (type.getName()) {
                    case ADV + "critereon.InventoryChangeTrigger", ADV + "criterion.InventoryChangeTrigger",
                         TRIGGERS + "InventoryChangeTrigger" -> named(type, "INVENTORY_CHANGED");
                    case ADV + "critereon.RecipeUnlockedTrigger", ADV + "criterion.RecipeUnlockedTrigger",
                         TRIGGERS + "RecipeUnlockedTrigger" -> named(type, "RECIPE_UNLOCKED");
                    case "net.minecraft.class_2066" -> resolve(type, "net.minecraft.class_175",
                            "net.minecraft.class_174", "field_1195", "$class_2068", "field_47263");
                    case "net.minecraft.class_2119" -> resolve(type, "net.minecraft.class_175",
                            "net.minecraft.class_174", "field_1207", "$class_2121", "field_47333");
                    default -> SKIP;
                };
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return SKIP;
            }
        }
    };

    private CriterionCodecs() {}

    private static Slot named(Class<?> type, String singleton) throws ReflectiveOperationException {
        String prefix = type.getName().startsWith(TRIGGERS) ? TRIGGERS : ADV;
        return resolve(type, prefix + "Criterion", prefix + "CriteriaTriggers", singleton, "$TriggerInstance", "CODEC");
    }

    private static Slot resolve(Class<?> type, String criterion, String holder, String singleton,
                                String instance, String codec) throws ReflectiveOperationException {
        ClassLoader loader = type.getClassLoader();
        Object trigger = constant(Class.forName(holder, false, loader), singleton, type);
        Object source = constant(Class.forName(type.getName() + instance, false, loader), codec, Codec.class);
        if (trigger == null || trigger.getClass() != type || !(source instanceof MapCodec.MapCodecCodec<?> wrapper)
                || wrapper.codec() == null || wrapper.codec().getClass().getEnclosingClass() != RecordCodecBuilder.class)
            return SKIP;
        return new Slot(criterion, trigger, wrapper);
    }

    private static Object constant(Class<?> owner, String name, Class<?> expected) throws ReflectiveOperationException {
        Field field = owner.getField(name);
        int mods = field.getModifiers();
        if (field.getDeclaringClass() != owner || !Modifier.isStatic(mods) || !Modifier.isFinal(mods)
                || field.getType() != expected) return null;
        return field.get(null);
    }

    private static final class Slot {
        final String criterion;
        final WeakReference<Object> trigger;
        final WeakReference<Codec<?>> source;
        // The decoder lambda captures the trigger. A strong reference to the wrapper would retain it too.
        volatile WeakReference<Codec<?>> mapped = new WeakReference<>(null);

        Slot(String criterion, Object trigger, Codec<?> source) {
            this.criterion = criterion;
            this.trigger = new WeakReference<>(trigger);
            this.source = new WeakReference<>(source);
        }

        boolean vanillaLambda(Object fn) {
            if (fn == null) return false;
            Class<?> type = fn.getClass();
            return type.isHidden() && type.isSynthetic() && type.getClassLoader() == CriterionCodecs.class.getClassLoader()
                    && type.getNestHost().getName().equals(criterion);
        }
    }

    /** Called after the original trigger.codec() and both lambda factories on every invocation. */
    @SuppressWarnings("unchecked")
    public static <A, B> Codec<B> xmap(Codec<A> source, Function<? super A, ? extends B> decode,
                                      Function<? super B, ? extends A> encode, Object trigger) {
        Slot slot = source == null || trigger == null ? SKIP : SLOTS.get(trigger.getClass());
        if (slot == SKIP || !slot.trigger.refersTo(trigger) || !slot.source.refersTo(source)
                || !slot.vanillaLambda(decode) || !slot.vanillaLambda(encode)) {
            Stats.CRI_SKIP.hit();
            return source.xmap(decode, encode);
        }
        Codec<?> cached = slot.mapped.get();
        if (cached != null) {
            Stats.CRI_HIT.hit();
            return (Codec<B>) cached;
        }
        // Concurrent misses may construct the same immutable adapter independently.
        Codec<B> mapped = source.xmap(decode, encode);
        slot.mapped = new WeakReference<>(mapped);
        Stats.CRI_MISS.hit();
        return mapped;
    }
}

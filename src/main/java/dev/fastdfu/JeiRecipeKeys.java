package dev.fastdfu;

import it.unimi.dsi.fastutil.HashCommon;
import java.util.HashMap;
import java.util.function.BiConsumer;

/**
 * Scratch space for exactly one JEI RecipeMap.addRecipe call. All its temporary
 * IngredientUidIndex entries would have the same MatchBuckets(TRUE, null).
 * Only the distinct keys are needed. No ingredient escapes via this helper.
 */
public final class JeiRecipeKeys {
    private HashMap<Object,Row> rows;

    public void add(Object type, Object uid) {
        if (rows == null) rows = new HashMap<>();
        rows.computeIfAbsent(type, ignored -> new Row()).add(uid);
    }

    public void forEach(BiConsumer<Object,Object> sink) {
        if (rows != null) rows.forEach((type, row) -> row.emit(type, sink));
    }

    // Match the pinned fastutil 8.5.12 map's order even at capacity changes.
    // ObjectOpenHashSet would compare in the opposite direction. We preserve
    // the lookup, then the put on a miss, including calls to user hash/equals.
    private static final class Row {
        private static final int INITIAL = 32;
        private Object single;
        private int singleSlot, size;
        private boolean hasNull;
        private Object[] keys;

        void add(Object uid) {
            if (uid == null) {
                if (hasNull) return;
                hasNull = true;
            } else if (keys == null) {
                int first = HashCommon.mix(uid.hashCode()) & (INITIAL - 1);
                if (single != null && singleSlot == first && uid.equals(single)) return;
                int second = HashCommon.mix(uid.hashCode()) & (INITIAL - 1);
                if (single == null) {
                    single = uid;
                    singleSlot = second;
                } else {
                    if (second == singleSlot) {
                        if (uid.equals(single)) return;
                        second = (second + 1) & (INITIAL - 1);
                    }
                    keys = new Object[INITIAL];
                    keys[singleSlot] = single;
                    keys[second] = uid;
                    single = null;
                }
            } else {
                if (find(keys, uid) >= 0) return;
                int pos = find(keys, uid);
                if (pos >= 0) return;
                keys[~pos] = uid;
            }
            ++size;
            if (keys != null && size > keys.length - (keys.length >>> 2)) grow();
        }

        private static int find(Object[] table, Object uid) {
            int mask = table.length - 1;
            int pos = HashCommon.mix(uid.hashCode()) & mask;
            while (table[pos] != null) {
                if (uid.equals(table[pos])) return pos;
                pos = (pos + 1) & mask;
            }
            return ~pos;
        }

        private void grow() {
            int next = HashCommon.arraySize(size + 1, 0.75f);
            Object[] bigger = new Object[next];
            for (int i = keys.length - 1; i >= 0; --i) {
                Object uid = keys[i];
                if (uid == null) continue;
                int pos = HashCommon.mix(uid.hashCode()) & (next - 1);
                while (bigger[pos] != null) pos = (pos + 1) & (next - 1);
                bigger[pos] = uid;
            }
            keys = bigger;
        }

        void emit(Object type, BiConsumer<Object,Object> sink) {
            Stats.JEI_RECIPE_ROWS.hit();
            Stats.JEI_RECIPE_KEYS.add(size);
            if (hasNull) sink.accept(type, null);
            if (keys == null) {
                if (single != null) sink.accept(type, single);
                return;
            }
            for (int i = keys.length - 1; i >= 0; --i) {
                if (keys[i] != null) sink.accept(type, keys[i]);
            }
        }
    }
}

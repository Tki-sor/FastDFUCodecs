package dev.fastdfu;

import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSpliterator;
import it.unimi.dsi.fastutil.objects.ObjectSpliterators;
import java.io.Serializable;
import java.util.Comparator;
import java.util.NoSuchElementException;
import java.util.SortedSet;
import java.util.Spliterator;
import java.util.function.Consumer;

/**
 * Append-only during ModernFix's ModelBakeEventHelper constructor, then read through
 * unmodifiable keys or the helper's entry iterator. No global cache or model references.
 */
public final class ModelLocations<K> extends AbstractObjectSet<K> implements SortedSet<K>, Serializable {
    private static final long serialVersionUID = 1L;
    private final ObjectOpenHashSet<K> keys;
    private final ObjectArrayList<K> order;

    public ModelLocations(int expected) {
        keys = new ObjectOpenHashSet<>(expected);
        // ModernFix counts states + items, then also appends registry and resource-only keys.
        // Leave a small margin to avoid copying the full array on the first such key.
        order = new ObjectArrayList<>(expected + (expected >>> 5));
    }

    @Override public boolean add(K key) {
        if (!keys.add(key)) return false;
        order.add(key);
        return true;
    }

    @Override public boolean contains(Object key) { return keys.contains(key); }
    @Override public int size() { return order.size(); }

    @Override public ObjectIterator<K> iterator() {
        // Keep removal disabled. Like fastutil's linked iterator, consume the current
        // element before calling the action and do nothing if already exhausted.
        K[] data = order.elements();
        int end = order.size();
        return new ObjectIterator<>() {
            private int index;
            @Override public boolean hasNext() { return index < end; }
            @Override public K next() {
                if (index == end) throw new NoSuchElementException();
                return data[index++];
            }
            @Override public void forEachRemaining(Consumer<? super K> action) {
                while (index < end) action.accept(data[index++]);
            }
        };
    }

    @Override public void forEach(Consumer<? super K> action) {
        K[] data = order.elements();
        for (int i = 0, end = order.size(); i < end; i++) action.accept(data[i]);
    }

    // ObjectLinkedOpenHashSet implements SortedSet, so Guava Sets.filter selects its
    // sorted view. The actual encounter order is insertion order, without SORTED.
    @Override public ObjectSpliterator<K> spliterator() {
        return ObjectSpliterators.asSpliterator(iterator(), size(),
                Spliterator.ORDERED | Spliterator.SIZED | Spliterator.DISTINCT);
    }
    @Override public Comparator<? super K> comparator() { return null; }
    @Override public K first() {
        if (isEmpty()) throw new NoSuchElementException();
        return order.get(0);
    }
    @Override public K last() {
        if (isEmpty()) throw new NoSuchElementException();
        return order.get(size() - 1);
    }
    @Override public SortedSet<K> subSet(K from, K to) { throw new UnsupportedOperationException(); }
    @Override public SortedSet<K> headSet(K to) { throw new UnsupportedOperationException(); }
    @Override public SortedSet<K> tailSet(K from) { throw new UnsupportedOperationException(); }
}

package dev.fastdfu.transform;

import org.objectweb.asm.tree.ClassNode;

/** Keep fastutil and game classes unlinked, even for missing or malformed inputs. */
public final class CheckEmptyMapGate {
    public static void main(String[] args) {
        boolean expected = Boolean.parseBoolean(args[0]);
        if (EmptyMapPatch.available() != expected) throw new AssertionError("gate");
        if (!expected) {
            var n = new ClassNode();
            try {
                EmptyMapPatch.apply(n);
                throw new AssertionError("accepted");
            } catch (IllegalStateException correct) {
                if (!n.methods.isEmpty() || !n.fields.isEmpty()) throw new AssertionError("mutation");
            }
        }
        System.out.println("ok available=" + expected);
    }
}

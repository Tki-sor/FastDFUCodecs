package dev.fastdfu;

import java.util.function.IntFunction;
import java.util.function.Supplier;

/** One instance per original non-capturing registration site. Only the dispatcher is shared. */
public final class RegistrySupplier implements Supplier<Object> {
    private final IntFunction<?> dispatch;
    private final int slot;

    public RegistrySupplier(IntFunction<?> dispatch, int slot) {
        this.dispatch = dispatch;
        this.slot = slot;
        Stats.REGISTRY_FACTORY.hit();
    }

    @Override public Object get() {
        Stats.REGISTRY_INVOKE.hit();
        return dispatch.apply(slot);
    }
}

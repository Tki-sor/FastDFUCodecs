package dev.fastdfu;

import net.fabricmc.api.ModInitializer;

public final class FabricEntry implements ModInitializer {
    @Override public void onInitialize() { Stats.startup(); }
}

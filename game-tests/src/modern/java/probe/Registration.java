package probe;

import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.FunctionGameTestInstance;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.valueproviders.ClampedNormalFloat;
import net.minecraft.util.valueproviders.ClampedNormalInt;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

final class Registration {
    static void register(IEventBus bus) {
        var id = Identifier.fromNamespaceAndPath("fastdfuprobe", "decode");
        var functions = DeferredRegister.create(Registries.TEST_FUNCTION, "fastdfuprobe");
        functions.register("decode", () -> helper -> Probe.run(helper, ClampedNormalFloat.MAP_CODEC.codec(), ClampedNormalInt.MAP_CODEC.codec()));
        functions.register(bus);
        bus.addListener((RegisterGameTestsEvent event) -> {
            var environment = event.registerEnvironment(id);
            var structure = Identifier.fromNamespaceAndPath("fastdfuprobe", "empty");
            event.registerTest(id, new FunctionGameTestInstance(ResourceKey.create(Registries.TEST_FUNCTION, id),
                    new TestData<>(environment, structure, 1200, 0, true)));
        });
    }
}

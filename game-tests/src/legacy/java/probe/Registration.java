package probe;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.valueproviders.ClampedNormalFloat;
import net.minecraft.util.valueproviders.ClampedNormalInt;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("fastdfuprobe")
@PrefixGameTestTemplate(false)
public final class Registration {
    static void register(IEventBus bus) {}

    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void decode(GameTestHelper helper) {
        Probe.run(helper, ClampedNormalFloat.CODEC.codec(), ClampedNormalInt.CODEC.codec());
    }
}

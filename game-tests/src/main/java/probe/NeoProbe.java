package probe;

import net.neoforged.fml.common.Mod;
import net.neoforged.bus.api.IEventBus;
import com.mojang.serialization.codecs.RecordCodecBuilder;

@Mod("fastdfuprobe")
public final class NeoProbe {
    public NeoProbe(IEventBus bus) {
        String profile = System.getProperty("fastdfuprobe.profile");
        String enabled = System.getProperty("fastdfucodecs.enabled");
        String merge = System.getProperty("fastdfucodecs.merge");
        String plan = System.getProperty("fastdfucodecs.plan");
        String threshold = System.getProperty("fastdfucodecs.threshold");
        System.out.printf("[probe] profile=%s enabledProperty=%s mergeProperty=%s planProperty=%s thresholdProperty=%s%n",
                profile, enabled, merge, plan, threshold);
        if (merge != null || threshold != null
                || ("disabled".equals(profile) ? !"false".equals(enabled) : enabled != null)
                || ("merge".equals(profile) ? !"false".equals(plan) : plan != null)) {
            throw new IllegalStateException("GameTest profile contaminated by external launch flags");
        }
        Class<?> builder = RecordCodecBuilder.class;
        System.out.printf("[probe] builder=%s loader=%s module=%s fixture=%s canReadFixture=%s sameLoader=%s sameLayer=%s%n",
                builder.getName(), builder.getClassLoader(), builder.getModule(), getClass().getModule(),
                builder.getModule().canRead(getClass().getModule()),
                builder.getClassLoader() == getClass().getClassLoader(),
                builder.getModule().getLayer() == getClass().getModule().getLayer());
        Registration.register(bus);
    }
}

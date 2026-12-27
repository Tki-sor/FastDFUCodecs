package dev.fastdfuprobe.mixin;

import dev.fastdfuprobe.Probe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.server.Main", remap = false)
abstract class AfterBootstrap {
    @Inject(method = "main([Ljava/lang/String;)V", at = @At("RETURN"), require = 1)
    private static void fastdfu$check(String[] args, CallbackInfo info) throws ReflectiveOperationException {
        for (String arg : args) if (arg.equals("--initSettings")) Probe.run();
    }
}

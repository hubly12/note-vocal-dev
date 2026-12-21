package kr.noteblock.notevocal.platform.mixin;

import kr.noteblock.notevocal.platform.PlatformHost;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets the active module see (and mute) the sound of a note block before the sound engine starts it. */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void notevocal$play(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        float pitch = sound instanceof SoundPitchAccess a ? a.notevocal$pitch() : 1f;
        if (PlatformHost.onSound(sound, pitch)) cir.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
    }
}

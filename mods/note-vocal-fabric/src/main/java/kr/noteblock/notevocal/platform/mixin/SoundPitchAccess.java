package kr.noteblock.notevocal.platform.mixin;

import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The pitch factor of a sound instance as it was created (a note block's 2^((note-12)/12)). {@code getPitch()} also multiplies by
 * the sound file's own pitch and needs the sound resolved, which has not happened yet when the sound engine is asked to play it.
 */
@Mixin(AbstractSoundInstance.class)
public interface SoundPitchAccess {
    @Accessor("pitch")
    float notevocal$pitch();
}

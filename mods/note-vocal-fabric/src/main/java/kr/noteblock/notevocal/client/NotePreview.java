package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.NoteBlock;

/** Local preview of what a click assigned: the syllable at the block's own pitch. */
final class NotePreview {
    private NotePreview() {
    }

    static void preview(BlockPos pos) {
        VocalData d = VocalState.pending.get(pos.asLong());
        if (d == null || !VocalAudio.available()) return;
        VoiceParams params = VocalState.paramsOf(d.voiceId());
        if (params != null) params = d.ext().apply(params);
        Minecraft mc = Minecraft.getInstance();
        if (params == null || mc.level == null) return;
        float midi = 66;
        var state = mc.level.getBlockState(pos);
        if (state.hasProperty(NoteBlock.NOTE)) midi = 54 + state.getValue(NoteBlock.NOTE);
        VocalAudio.previewData(params, d, midi);
    }
}

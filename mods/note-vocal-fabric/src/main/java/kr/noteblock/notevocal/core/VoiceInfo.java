package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VoiceParams;

import java.util.UUID;

/** One entry of {@code notevocal:voices}. */
public record VoiceInfo(int id, String name, UUID owner, VoiceParams params) {
}

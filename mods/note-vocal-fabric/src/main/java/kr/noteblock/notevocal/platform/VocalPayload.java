package kr.noteblock.notevocal.platform;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * One NoteVocal message: the payload bytes after the channel id, exactly as docs/note-vocal.md describes them (the codecs
 * are in {@code kr.noteblock.notevocal.core.Messages}, which has no Minecraft dependency).
 */
public record VocalPayload(Type<VocalPayload> type, byte[] data) implements CustomPacketPayload {
    public static final Type<VocalPayload> HELLO = type("hello"), QUERY = type("query"), EDIT = type("edit"),
        VOICE_EDIT = type("voice_edit"), VOICE_DELETE = type("voice_delete"),
        VOICES = type("voices"), SING = type("sing"), BLOCKS = type("blocks"), RESULT = type("result"), CLEARED = type("cleared");

    public static Type<VocalPayload> type(String path) {
        return new Type<>(Identifier.fromNamespaceAndPath("notevocal", path));
    }

    public static StreamCodec<FriendlyByteBuf, VocalPayload> codec(Type<VocalPayload> type) {
        return StreamCodec.of(
            (buf, payload) -> buf.writeBytes(payload.data()),
            buf -> {
                byte[] data = new byte[buf.readableBytes()];
                buf.readBytes(data);
                return new VocalPayload(type, data);
            });
    }

    public VocalPayload(Type<VocalPayload> type, byte[] data) {
        this.type = type;
        this.data = data;
    }
}

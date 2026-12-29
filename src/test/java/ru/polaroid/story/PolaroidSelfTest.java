package ru.polaroid.story;

import com.google.gson.Gson;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.PhotoMetadata;
import ru.polaroid.story.network.PolaroidPackets;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PolaroidSelfTest {
    @Test
    void metadataSurvivesNbtAndGsonRoundTrips() {
        UUID photographer = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID friend = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID stranger = UUID.fromString("33333333-3333-3333-3333-333333333333");
        PhotoMetadata original = new PhotoMetadata(
                UUID.fromString("44444444-4444-4444-4444-444444444444"),
                "Мы друзья?", "friends", photographer, "Фотограф",
                List.of(new PhotoMetadata.Participant(photographer, "Фотограф"),
                        new PhotoMetadata.Participant(friend, "Друг")),
                1760000000000L, "minecraft:overworld", 10.5, 64, -20.25, 512, 384);

        PhotoMetadata fromNbt = PhotoMetadata.fromNbt(original.toNbt());
        assertEquals(original.id, fromNbt.id);
        assertEquals("Мы друзья?", fromNbt.caption);
        assertEquals(2, fromNbt.participants.size());
        assertTrue(fromNbt.involves(friend));
        assertFalse(fromNbt.involves(stranger));
        assertEquals(-20.25, fromNbt.z);

        Gson gson = new Gson();
        PhotoMetadata fromJson = gson.fromJson(gson.toJson(original), PhotoMetadata.class);
        assertEquals(original.id, fromJson.id);
        assertEquals("Друг", fromJson.participants.get(1).name);
        assertEquals(512, fromJson.width);
        assertTrue(fromJson.involves(photographer));
    }

    @Test
    void clientPayloadPreservesRussianTextUuidAndBinaryChunk() {
        NbtCompound data = new NbtCompound();
        UUID id = UUID.fromString("55555555-5555-5555-5555-555555555555");
        byte[] bytes = new byte[12000];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (i * 31);
        data.putUuid("id", id);
        data.putString("reason", "Фотография готова: океан и джунгли");
        data.putInt("index", 7);
        data.putByteArray("bytes", bytes);
        PolaroidPackets.C2S original = new PolaroidPackets.C2S("chunk", data);

        RegistryByteBuf buf = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            PolaroidPackets.C2S.CODEC.encode(buf, original);
            PolaroidPackets.C2S decoded = PolaroidPackets.C2S.CODEC.decode(buf);
            assertEquals("chunk", decoded.action());
            assertEquals(id, decoded.data().getUuid("id"));
            assertEquals("Фотография готова: океан и джунгли", decoded.data().getString("reason"));
            assertEquals(7, decoded.data().getInt("index"));
            assertArrayEquals(bytes, decoded.data().getByteArray("bytes"));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void serverPayloadRoundTrip() {
        NbtCompound data = new NbtCompound();
        data.putBoolean("active", true);
        data.putString("caption", "Мы друзья?");
        PolaroidPackets.S2C original = new PolaroidPackets.S2C("pose", data);
        RegistryByteBuf buf = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            PolaroidPackets.S2C.CODEC.encode(buf, original);
            PolaroidPackets.S2C decoded = PolaroidPackets.S2C.CODEC.decode(buf);
            assertEquals("pose", decoded.action());
            assertTrue(decoded.data().getBoolean("active"));
            assertEquals("Мы друзья?", decoded.data().getString("caption"));
        } finally {
            buf.release();
        }
    }
}

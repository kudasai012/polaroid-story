package ru.polaroid.story.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import ru.polaroid.story.PolaroidStoryMod;

import java.util.Objects;

public final class PolaroidPackets {
    private PolaroidPackets() {}

    public record C2S(String action, NbtCompound data) implements CustomPayload {
        public static final Id<C2S> ID = new Id<>(PolaroidStoryMod.id("c2s"));
        public static final PacketCodec<RegistryByteBuf, C2S> CODEC = new PacketCodec<>() {
            @Override public void encode(RegistryByteBuf buf, C2S value) {
                buf.writeString(value.action, 32);
                buf.writeNbt(value.data);
            }
            @Override public C2S decode(RegistryByteBuf buf) {
                String action = buf.readString(32);
                NbtCompound data = buf.readNbt();
                return new C2S(action, data == null ? new NbtCompound() : data);
            }
        };
        public C2S {
            Objects.requireNonNull(action);
            data = data == null ? new NbtCompound() : data;
        }
        @Override public Id<C2S> getId() { return ID; }
    }

    public record S2C(String action, NbtCompound data) implements CustomPayload {
        public static final Id<S2C> ID = new Id<>(PolaroidStoryMod.id("s2c"));
        public static final PacketCodec<RegistryByteBuf, S2C> CODEC = new PacketCodec<>() {
            @Override public void encode(RegistryByteBuf buf, S2C value) {
                buf.writeString(value.action, 32);
                buf.writeNbt(value.data);
            }
            @Override public S2C decode(RegistryByteBuf buf) {
                String action = buf.readString(32);
                NbtCompound data = buf.readNbt();
                return new S2C(action, data == null ? new NbtCompound() : data);
            }
        };
        public S2C {
            Objects.requireNonNull(action);
            data = data == null ? new NbtCompound() : data;
        }
        @Override public Id<S2C> getId() { return ID; }
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(C2S.ID, C2S.CODEC);
        PayloadTypeRegistry.playS2C().register(S2C.ID, S2C.CODEC);
    }

    public static C2S c2s(String action) { return new C2S(action, new NbtCompound()); }
    public static C2S c2s(String action, NbtCompound data) { return new C2S(action, data); }
    public static S2C s2c(String action, NbtCompound data) { return new S2C(action, data); }
}

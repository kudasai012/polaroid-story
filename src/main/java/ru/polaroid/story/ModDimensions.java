package ru.polaroid.story;

import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;

public final class ModDimensions {
    public static final RegistryKey<World> CUTSCENE_WORLD =
            RegistryKey.of(RegistryKeys.WORLD, PolaroidStoryMod.id("cutscene"));

    private ModDimensions() {}

    public static ServerWorld cutsceneWorld(MinecraftServer server) {
        return server.getWorld(CUTSCENE_WORLD);
    }
}

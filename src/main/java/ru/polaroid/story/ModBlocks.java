package ru.polaroid.story;

import net.minecraft.block.AbstractBlock;
import net.minecraft.block.Block;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;

public final class ModBlocks {
    public static final Block STORY_CAMERA = Registry.register(Registries.BLOCK,
            PolaroidStoryMod.id("story_camera"),
            new StoryCameraBlock(AbstractBlock.Settings.create().strength(-1.0f).nonOpaque()));

    private ModBlocks() {}

    public static void register() { /* Forces static registration. */ }
}

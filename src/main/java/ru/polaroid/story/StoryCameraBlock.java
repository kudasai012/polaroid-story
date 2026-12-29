package ru.polaroid.story;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** The one-shot, right-clickable camera prop left at the end of the intro cutscene. */
public final class StoryCameraBlock extends Block {
    public StoryCameraBlock(Settings settings) {
        super(settings);
    }

    @Override
    protected ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player,
                                 BlockHitResult hit) {
        if (world.isClient) return ActionResult.SUCCESS;
        if (player instanceof net.minecraft.server.network.ServerPlayerEntity serverPlayer) {
            StoryCampaign.beginStoryCameraCutscene(serverPlayer, pos);
        }
        return ActionResult.CONSUME;
    }
}

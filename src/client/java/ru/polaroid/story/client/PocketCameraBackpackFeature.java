package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PocketInventoryAccess;

/**
 * Renders the existing detailed camera-world model as a back-mounted pack.
 * As a FeatureRenderer this runs inside LivingEntityRenderer's body-yaw transform;
 * unlike a tail injection, it cannot become detached while the player turns.
 */
public final class PocketCameraBackpackFeature extends FeatureRenderer<
        AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
    public PocketCameraBackpackFeature(
            FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> context) {
        super(context);
    }

    @Override
    public void render(MatrixStack matrices, VertexConsumerProvider vertices, int light,
                       AbstractClientPlayerEntity player, float limbAngle, float limbDistance,
                       float tickDelta, float animationProgress, float headYaw, float headPitch) {
        ItemStack camera = ItemStack.EMPTY;
        var pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int i = 0; i < pockets.size(); i++) {
            if (pockets.getStack(i).isOf(ModItems.CAMERA)) {
                camera = pockets.getStack(i);
                break;
            }
        }
        if (camera.isEmpty()) return;

        matrices.push();
        try {
            // FeatureRenderer's matrix is already in player-model space with the
            // entity's interpolated body yaw applied. Anchor directly to the torso.
            getContextModel().body.rotate(matrices);
            // ModelPart coordinates point +Y downward; this puts the pack at torso
            // center. +Z is the outward-facing back plane of the player model.
            matrices.translate(0.0, 0.38, 0.40);
            // Use the same detailed baked camera model as in the world, but its
            // dedicated FIXED transform (not the head transform) for an upright pack.
            MinecraftClient.getInstance().getItemRenderer().renderItem(
                    player, camera, ModelTransformationMode.FIXED, false, matrices, vertices,
                    player.getWorld(), light, OverlayTexture.DEFAULT_UV, player.getId());
        } finally {
            matrices.pop();
        }
    }
}

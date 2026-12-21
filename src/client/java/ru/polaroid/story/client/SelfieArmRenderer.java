package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import net.minecraft.util.math.RotationAxis;
import ru.polaroid.story.ModItems;

/** A stable, enlarged foreground arm and camera matching the selfie sketch. */
public final class SelfieArmRenderer {
    private SelfieArmRenderer() {}

    public static boolean render(HeldItemRenderer renderer, AbstractClientPlayerEntity player, Hand hand,
                                 ItemStack stack, MatrixStack matrices, VertexConsumerProvider vertices,
                                 int light) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (!PhotoClient.isViewfinderActive() || player != client.player || !stack.isOf(ModItems.CAMERA)) {
            return false;
        }
        Arm arm = hand == Hand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
        boolean right = arm == Arm.RIGHT;
        float side = right ? 1.0f : -1.0f;

        matrices.push();
        try {
            applySelfieTransform(matrices, side);
            renderHoldingArm(client, player, arm, side, matrices, vertices, light);
        } finally {
            matrices.pop();
        }

        matrices.push();
        try {
            applySelfieTransform(matrices, side);
            ModelTransformationMode mode = right
                    ? ModelTransformationMode.FIRST_PERSON_RIGHT_HAND
                    : ModelTransformationMode.FIRST_PERSON_LEFT_HAND;
            renderer.renderItem(player, stack, mode, !right, matrices, vertices, light);
        } finally {
            matrices.pop();
        }
        return true;
    }

    private static void applySelfieTransform(MatrixStack matrices, float side) {
        // Move the default right-handed pose toward the left foreground, as in
        // sketch 3. The same transform is used for arm and item so they stay joined.
        matrices.translate(side > 0 ? -0.72 : 0.30, -0.18, 0.10);
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(side * -16.0f));
        matrices.scale(1.28f, 1.28f, 1.28f);
    }

    /** Vanilla's arm-holding-item pose with zero swing/equip for a steady viewfinder. */
    private static void renderHoldingArm(MinecraftClient client, AbstractClientPlayerEntity player,
                                         Arm arm, float side, MatrixStack matrices,
                                         VertexConsumerProvider vertices, int light) {
        matrices.translate(side * 0.64f, -0.6f, -0.72f);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(side * 45.0f));
        matrices.translate(-side, 3.6f, 3.5f);
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(side * 120.0f));
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(200.0f));
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(side * -135.0f));
        matrices.translate(side * 5.6f, 0.0f, 0.0f);

        PlayerEntityRenderer renderer = (PlayerEntityRenderer) client.getEntityRenderDispatcher()
                .getRenderer(client.player);
        if (arm == Arm.RIGHT) renderer.renderRightArm(matrices, vertices, light, player);
        else renderer.renderLeftArm(matrices, vertices, light, player);
    }
}

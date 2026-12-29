package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import org.joml.Quaternionf;
import ru.polaroid.story.ModItems;

/**
 * Renders the 3D Polaroid camera inside the photographer's raised upper hand
 * during the side-by-side bed hug cutscene.
 */
public final class SleepCameraFeature extends FeatureRenderer<
        AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
    private static final ItemStack CAMERA_STACK = new ItemStack(ModItems.CAMERA);

    public SleepCameraFeature(
            FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> context) {
        super(context);
    }

    @Override
    public void render(MatrixStack matrices, VertexConsumerProvider vertices, int light,
                       AbstractClientPlayerEntity player, float limbAngle, float limbDistance,
                       float tickDelta, float animationProgress, float headYaw, float headPitch) {
        if (!SleepCutsceneClient.isPhotographer(player)) return;
        float raise = SleepCutsceneClient.cameraRaiseProgress();
        if (raise < 0.05f) return;
        SleepCutsceneClient.BodyTransform body = SleepCutsceneClient.computeBodyTransform(player);
        if (body == null) return;

        boolean rightIsUpper = body.rightIsUpper();
        ModelPart arm = rightIsUpper ? getContextModel().rightArm : getContextModel().leftArm;

        matrices.push();
        try {
            arm.rotate(matrices);
            // Move down the arm to the palm in model space (+Y is down the arm).
            float palmX = rightIsUpper ? -0.0625f : 0.0625f;
            matrices.translate(palmX, 0.625f, -0.08f);
            MinecraftClient client = MinecraftClient.getInstance();
            if (player == client.player) {
                org.joml.Vector3f viewPos = new org.joml.Vector3f();
                matrices.peek().getPositionMatrix().transformPosition(viewPos);
                net.minecraft.util.math.Vec3d camPos = client.gameRenderer.getCamera().getPos();
                SleepCutsceneClient.recordHeldCameraWorldPos(
                        new net.minecraft.util.math.Vec3d(camPos.x + viewPos.x, camPos.y + viewPos.y, camPos.z + viewPos.z));
                // Don't draw the camera mesh right in front of its own lens while the viewfinder is active.
                if (SleepCutsceneClient.isPhotoPhase()) return;
            }
            // Orient the camera lens downward/inward toward the hugging pair.
            matrices.multiply(new Quaternionf().rotationX((float) Math.toRadians(60.0)));
            matrices.multiply(new Quaternionf().rotationZ((float) Math.PI));
            float scale = 0.72f * Math.min(1.0f, raise * 1.4f);
            matrices.scale(scale, scale, scale);

            client.getItemRenderer().renderItem(
                    player, CAMERA_STACK, ModelTransformationMode.FIXED, false,
                    matrices, vertices, player.getWorld(), light,
                    OverlayTexture.DEFAULT_UV, player.getId());
        } finally {
            matrices.pop();
        }
    }
}

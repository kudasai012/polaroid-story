package ru.polaroid.story.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.item.ItemRenderer;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.client.CameraWorldModel;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;

/** Selects the original 3D world model without changing the vanilla GUI icon. */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    private static final String BASIC = "renderItem(Lnet/minecraft/item/ItemStack;"
            + "Lnet/minecraft/client/render/model/json/ModelTransformationMode;Z"
            + "Lnet/minecraft/client/util/math/MatrixStack;"
            + "Lnet/minecraft/client/render/VertexConsumerProvider;II"
            + "Lnet/minecraft/client/render/model/BakedModel;)V";
    private static final String ENTITY = "renderItem(Lnet/minecraft/entity/LivingEntity;"
            + "Lnet/minecraft/item/ItemStack;"
            + "Lnet/minecraft/client/render/model/json/ModelTransformationMode;Z"
            + "Lnet/minecraft/client/util/math/MatrixStack;"
            + "Lnet/minecraft/client/render/VertexConsumerProvider;"
            + "Lnet/minecraft/world/World;III)V";

    @Inject(
            method = "renderBakedItemModel(Lnet/minecraft/client/render/model/BakedModel;"
                    + "Lnet/minecraft/item/ItemStack;IILnet/minecraft/client/util/math/MatrixStack;"
                    + "Lnet/minecraft/client/render/VertexConsumer;)V",
            at = @At("HEAD"), cancellable = true
    )
    private void polaroid$captureActualLensPosition(BakedModel model, ItemStack stack,
                                                     int light, int overlay, MatrixStack matrices,
                                                     VertexConsumer vertexConsumer, CallbackInfo ci) {
        if (!stack.isOf(ModItems.CAMERA) || !CameraWorldModel.isCapturingHeldLens()) return;
        // MatrixStack already includes the entity arm, third-person hand display
        // transform, and model-center translation. Transform the actual front
        // face center of camera_world's lens (13/16 block along model +Z).
        var matrix = matrices.peek().getPositionMatrix();
        Vector3f lens = matrix.transformPosition(new Vector3f(0.5f, 0.525f, 0.8125f));
        Vec3d cameraOrigin = MinecraftClient.getInstance().gameRenderer.getCamera().getPos();
        PhotoClient.captureHeldCameraLens(cameraOrigin.add(lens.x, lens.y, lens.z));
        // This hook is enabled only while rendering the local photographer's
        // held camera in selfie mode. Suppress the model on this client; remote
        // players render their own copies normally and continue to see it in hand.
        ci.cancel();
    }

    @Inject(method = BASIC, at = @At("HEAD"), cancellable = true)
    private void polaroid$renderWorldModel(ItemStack stack, ModelTransformationMode mode, boolean leftHand,
                                           MatrixStack matrices, VertexConsumerProvider vertices,
                                           int light, int overlay, BakedModel model, CallbackInfo ci) {
        ItemRenderer renderer = (ItemRenderer) (Object) this;
        if (CameraWorldModel.shouldReplace(stack, mode)
                && CameraWorldModel.renderBasic(renderer, stack, mode, leftHand, matrices, vertices, light, overlay)) {
            ci.cancel();
        }
    }

    @Inject(method = ENTITY, at = @At("HEAD"), cancellable = true)
    private void polaroid$renderEntityWorldModel(LivingEntity entity, ItemStack stack,
                                                 ModelTransformationMode mode, boolean leftHand,
                                                 MatrixStack matrices, VertexConsumerProvider vertices,
                                                 World world, int light, int overlay, int seed, CallbackInfo ci) {
        // Hide camera model for sleep cutscene participants when viewed by observer
        if (entity instanceof net.minecraft.client.network.AbstractClientPlayerEntity player
                && SleepCutsceneClient.isParticipant(player)
                && !SleepCutsceneClient.isLocalPhotographer()) {
            // Don't render held camera for cutscene participants when viewed by observer
            return;
        }
        ItemRenderer renderer = (ItemRenderer) (Object) this;
        if (CameraWorldModel.shouldReplace(stack, mode)
                && CameraWorldModel.renderEntity(renderer, entity, stack, mode, leftHand,
                        matrices, vertices, light, overlay)) {
            ci.cancel();
        }
    }
}

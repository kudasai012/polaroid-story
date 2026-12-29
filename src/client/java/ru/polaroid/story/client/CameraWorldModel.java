package ru.polaroid.story.client;

import net.fabricmc.fabric.api.client.model.loading.v1.FabricBakedModelManager;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.item.ItemRenderer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Identifier;
import org.joml.Quaternionf;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PolaroidStoryMod;

/** Loads the original block camera and keeps vanilla item rendering semantics. */
public final class CameraWorldModel {
    public static final Identifier MODEL_ID = PolaroidStoryMod.id("item/camera_world");
    private static final ThreadLocal<Integer> RENDER_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Boolean> CAPTURING_HELD_LENS = ThreadLocal.withInitial(() -> false);

    private CameraWorldModel() {}

    public static void register() {
        ModelLoadingPlugin.register(context -> context.addModels(MODEL_ID));
    }

    public static boolean shouldReplace(ItemStack stack, ModelTransformationMode mode) {
        return RENDER_DEPTH.get() == 0 && stack.isOf(ModItems.CAMERA) && mode != ModelTransformationMode.GUI;
    }

    /** Ground/fixed and other callers that do not supply a living entity. */
    public static boolean renderBasic(ItemRenderer renderer, ItemStack stack, ModelTransformationMode mode,
                                      boolean leftHand, MatrixStack matrices, VertexConsumerProvider vertices,
                                      int light, int overlay) {
        BakedModel worldModel = worldModel();
        if (worldModel == null) return false;
        matrices.push();
        try {
            renderGuarded(renderer, stack, mode, leftHand, matrices, vertices, light, overlay, worldModel);
        } finally {
            matrices.pop();
        }
        return true;
    }

    /** First/third-person callers; active third-person arms get orientation compensation. */
    public static boolean renderEntity(ItemRenderer renderer, LivingEntity entity, ItemStack stack,
                                       ModelTransformationMode mode, boolean leftHand, MatrixStack matrices,
                                       VertexConsumerProvider vertices, int light, int overlay) {
        BakedModel worldModel = worldModel();
        if (worldModel == null) return false;
        MinecraftClient client = MinecraftClient.getInstance();
        boolean captureLens = entity == client.player && PhotoClient.isViewfinderActive()
                && (mode == ModelTransformationMode.THIRD_PERSON_RIGHT_HAND
                || mode == ModelTransformationMode.THIRD_PERSON_LEFT_HAND);
        boolean wasCapturing = CAPTURING_HELD_LENS.get();
        matrices.push();
        try {
            CAPTURING_HELD_LENS.set(wasCapturing || captureLens);
            renderGuarded(renderer, stack, mode, leftHand, matrices, vertices, light, overlay, worldModel);
        } finally {
            if (wasCapturing) CAPTURING_HELD_LENS.set(true);
            else CAPTURING_HELD_LENS.remove();
            matrices.pop();
        }
        return true;
    }

    public static boolean isCapturingHeldLens() {
        return CAPTURING_HELD_LENS.get();
    }

    private static BakedModel worldModel() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.getBakedModelManager() == null) return null;
        return ((FabricBakedModelManager) client.getBakedModelManager()).getModel(MODEL_ID);
    }

    private static void renderGuarded(ItemRenderer renderer, ItemStack stack, ModelTransformationMode mode,
                                      boolean leftHand, MatrixStack matrices, VertexConsumerProvider vertices,
                                      int light, int overlay, BakedModel worldModel) {
        int depth = RENDER_DEPTH.get();
        RENDER_DEPTH.set(depth + 1);
        try {
            // The mixin sees RENDER_DEPTH and lets this call use the complete vanilla path.
            renderer.renderItem(stack, mode, leftHand, matrices, vertices, light, overlay, worldModel);
        } finally {
            if (depth == 0) RENDER_DEPTH.remove();
            else RENDER_DEPTH.set(depth);
        }
    }

    private static void compensateActiveArm(LivingEntity entity, ModelTransformationMode mode,
                                            MatrixStack matrices) {
        if (!(entity instanceof AbstractClientPlayerEntity player)) return;
        Arm arm;
        if (mode == ModelTransformationMode.THIRD_PERSON_RIGHT_HAND) arm = Arm.RIGHT;
        else if (mode == ModelTransformationMode.THIRD_PERSON_LEFT_HAND) arm = Arm.LEFT;
        else return;

        PhotoClient.ArmAngles angles = PhotoClient.cameraArmAngles(player, arm);
        if (angles == null) return;

        // HeldItemFeatureRenderer has already applied A * F * handOffset, where
        // A=ModelPart.rotationZYX and F=Rx(-90)*Ry(180). Multiply by
        // C=F^-1*A^-1*F so A*F*C=F: the palm still moves the camera, while the
        // lens stays level instead of inheriting the raised arm's rotation.
        Quaternionf armRotation = new Quaternionf().rotationZYX(angles.roll(), angles.yaw(), angles.pitch());
        Quaternionf featureRotation = new Quaternionf()
                .rotationX((float) (-Math.PI / 2.0))
                .mul(new Quaternionf().rotationY((float) Math.PI));
        Quaternionf compensation = new Quaternionf(featureRotation).conjugate()
                .mul(new Quaternionf(armRotation).conjugate())
                .mul(featureRotation);
        matrices.multiply(compensation);
    }
}

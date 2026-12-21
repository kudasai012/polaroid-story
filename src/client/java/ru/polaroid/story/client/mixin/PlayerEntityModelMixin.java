package ru.polaroid.story.client.mixin;

import net.minecraft.client.model.ModelPart;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.PhotoClient;

/** Original extended-arm camera pose and physical-camera head tracking. */
@Mixin(PlayerEntityModel.class)
public abstract class PlayerEntityModelMixin {
    @Inject(method = "setAngles(Lnet/minecraft/entity/LivingEntity;FFFFF)V", at = @At("RETURN"))
    private void polaroid$applyCameraPose(LivingEntity entity, float limbAngle, float limbDistance,
                                          float animationProgress, float headYaw, float headPitch,
                                          CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayerEntity player)) return;
        // The local world body uses the same physical camera pose as remote
        // players, so the visible arm and held camera share one world transform.
        PlayerEntityModel<?> model = (PlayerEntityModel<?>) (Object) this;
        Hand hand = PhotoClient.cameraPoseHand(player);
        if (hand == null) {
            PhotoClient.clearCameraArmAngles(player);
            return;
        }

        Arm mainArm = player.getMainArm();
        boolean right = hand == Hand.MAIN_HAND ? mainArm == Arm.RIGHT : mainArm != Arm.RIGHT;
        Arm armType = right ? Arm.RIGHT : Arm.LEFT;
        ModelPart arm = right ? model.rightArm : model.leftArm;
        ModelPart sleeve = right ? model.rightSleeve : model.leftSleeve;
        PhotoClient.ArmAngles angles = PhotoClient.poseArmAngles(
                player, hand, armType, arm.pitch, arm.yaw, arm.roll);
        arm.pitch = angles.pitch();
        arm.yaw = angles.yaw();
        arm.roll = angles.roll();
        sleeve.copyTransform(arm);

        PhotoClient.CameraLook look = PhotoClient.cameraLook(player);
        if (look != null) {
            float progress = PhotoClient.cameraPoseProgress(player);
            model.head.yaw = MathHelper.lerp(progress, model.head.yaw, look.yaw());
            model.head.pitch = MathHelper.lerp(progress, model.head.pitch, look.pitch());
            model.head.roll = MathHelper.lerp(progress, model.head.roll, 0.0f);
            model.hat.copyTransform(model.head);
        }
    }
}

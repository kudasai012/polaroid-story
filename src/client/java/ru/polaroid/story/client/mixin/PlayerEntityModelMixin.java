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
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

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
        } else {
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

        StoryCutsceneClient.Pose cutscene = StoryCutsceneClient.poseFor(player);
        if (cutscene.active()) {
            applyStoryCutscenePose(model, cutscene);
        }
        if (SleepCutsceneClient.isParticipant(player)) {
            SleepCutsceneClient.applyPlayerPose(player, model);
        }
    }

    private static void applyStoryCutscenePose(PlayerEntityModel<?> model, StoryCutsceneClient.Pose pose) {
        float kneel = pose.kneel();
        float pickup = pose.pickup();
        float walk = pose.walk();

        // Walking cycle: legs and arms counter-swing around the rest pose, with
        // a slight torso twist and lean so the approach reads as real footsteps.
        if (walk > 0.001f) {
            float swing = MathHelper.sin(pose.walkPhase());
            model.rightLeg.pitch = lerp(model.rightLeg.pitch, swing * 0.85f, walk);
            model.leftLeg.pitch = lerp(model.leftLeg.pitch, -swing * 0.85f, walk);
            model.rightArm.pitch = lerp(model.rightArm.pitch, -swing * 0.60f, walk);
            model.leftArm.pitch = lerp(model.leftArm.pitch, swing * 0.60f, walk);
            model.rightArm.roll = lerp(model.rightArm.roll, 0.04f, walk);
            model.leftArm.roll = lerp(model.leftArm.roll, -0.04f, walk);
            model.body.pitch = lerp(model.body.pitch, 0.07f, walk);
            model.body.yaw = lerp(model.body.yaw, swing * 0.06f, walk);
            model.head.yaw = lerp(model.head.yaw, -swing * 0.04f, walk);
        }
        // Small tuck while hopping off a ledge down to the lower block.
        if (pose.air() > 0.001f) {
            float air = pose.air();
            model.rightLeg.pitch += air * 0.28f;   // trailing leg pulls back
            model.leftLeg.pitch -= air * 0.20f;    // leading leg reaches for the floor
            model.rightArm.pitch -= air * 0.22f;
            model.leftArm.pitch -= air * 0.22f;
        }

        // Bend down toward the camera (no leg flying up).
        model.body.pitch = lerp(model.body.pitch, 0.55f, kneel);
        model.body.pivotY = lerp(model.body.pivotY, 3.6f, kneel);
        model.body.pivotZ = lerp(model.body.pivotZ, -0.8f, kneel);

        model.head.pivotY = lerp(model.head.pivotY, 3.8f, kneel);
        model.head.pivotZ = lerp(model.head.pivotZ, -1.8f, kneel);
        model.head.pitch = lerp(model.head.pitch, 0.35f, kneel);

        // Legs stay grounded; slight bend for a natural crouch/reach.
        model.rightLeg.pitch = lerp(model.rightLeg.pitch, 0.20f, kneel);
        model.rightLeg.pivotY = lerp(model.rightLeg.pivotY, 12.0f, kneel);
        model.rightLeg.pivotZ = lerp(model.rightLeg.pivotZ, -0.2f, kneel);

        model.leftLeg.pitch = lerp(model.leftLeg.pitch, -0.12f, kneel);
        model.leftLeg.pivotY = lerp(model.leftLeg.pivotY, 12.0f, kneel);
        model.leftLeg.pivotZ = lerp(model.leftLeg.pivotZ, -0.8f, kneel);

        // Right arm reaches forward/down to the camera, then lifts it up.
        float reachPitch = -0.75f; // extended toward camera on the pedestal
        float holdPitch = -1.55f;  // lifted after pickup
        float rightPitch = pickup > 0.001f ? lerp(reachPitch, holdPitch, pickup) : reachPitch;
        model.rightArm.pitch = lerp(model.rightArm.pitch, rightPitch, kneel);
        model.rightArm.yaw = lerp(model.rightArm.yaw, -0.08f, kneel);
        model.rightArm.roll = lerp(model.rightArm.roll, 0.02f, kneel);
        model.rightArm.pivotY = lerp(model.rightArm.pivotY, 5.2f, kneel);
        model.rightArm.pivotZ = lerp(model.rightArm.pivotZ, -1.6f, kneel);

        model.leftArm.pitch = lerp(model.leftArm.pitch, 0.25f, kneel);
        model.leftArm.roll = lerp(model.leftArm.roll, -0.06f, kneel);
        model.leftArm.pivotY = lerp(model.leftArm.pivotY, 5.2f, kneel);
        model.leftArm.pivotZ = lerp(model.leftArm.pivotZ, -0.8f, kneel);

        // Keep clothing layers in sync with the posed limbs.
        model.hat.copyTransform(model.head);
        model.jacket.copyTransform(model.body);
        model.leftSleeve.copyTransform(model.leftArm);
        model.rightSleeve.copyTransform(model.rightArm);
        model.leftPants.copyTransform(model.leftLeg);
        model.rightPants.copyTransform(model.rightLeg);
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }
}

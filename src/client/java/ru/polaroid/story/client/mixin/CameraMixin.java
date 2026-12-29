package ru.polaroid.story.client.mixin;

import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.CutsceneCinematicClient;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.PolaroidCamera;
import ru.polaroid.story.client.ScreenShakeClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

@Mixin(Camera.class)
public abstract class CameraMixin implements PolaroidCamera {
    @Shadow protected abstract void setPos(Vec3d pos);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow private Vec3d pos;
    @Shadow private float yaw;
    @Shadow private float pitch;

    @Override
    public void polaroid$setGroupCamera(Vec3d pos, float yaw, float pitch) {
        setPos(pos);
        setRotation(yaw, pitch);
    }

    @Inject(method = "update", at = @At("RETURN"))
    private void polaroid$applyGroupCamera(BlockView area, Entity focusedEntity, boolean thirdPerson,
                                           boolean inverseView, float tickDelta, CallbackInfo ci) {
        PhotoClient.applyCamera((PolaroidCamera) this);
        CutsceneCinematicClient.applyCamera((PolaroidCamera) this);
        StoryCutsceneClient.applyCamera((PolaroidCamera) this, tickDelta);
        SleepCutsceneClient.applyCamera((PolaroidCamera) this, tickDelta);
        ScreenShakeClient.apply((PolaroidCamera) this, this.pos, this.yaw, this.pitch);
    }
}

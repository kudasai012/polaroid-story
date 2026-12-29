package ru.polaroid.story.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.ItemEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.ModItems;

/** Renders only the one-time story artifact as a steady, block-like model. */
@Mixin(ItemEntityRenderer.class)
public abstract class StoryArtifactRenderMixin {
    @Inject(method = "render(Lnet/minecraft/entity/ItemEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at = @At("HEAD"), cancellable = true)
    private void polaroid$renderStoryArtifact(ItemEntity entity, float yaw, float tickDelta,
                                              MatrixStack matrices, VertexConsumerProvider vertices,
                                              int light, CallbackInfo ci) {
        ItemStack stack = entity.getStack();
        if (!stack.isOf(ModItems.CAMERA)) return;
        var data = stack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
        if (data == null || !data.copyNbt().getBoolean("polaroid_story_artifact")) return;

        matrices.push();
        matrices.translate(0.0, 0.16, 0.0);
        if (!entity.isOnGround()) {
            var customData = stack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
            if (customData != null) {
                var nbt = customData.copyNbt();
                matrices.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_Z
                        .rotationDegrees(nbt.getFloat("story_tilt_z")));
                matrices.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_X
                        .rotationDegrees(nbt.getFloat("story_tilt_x")));
            }
        }
        matrices.scale(1.8f, 1.8f, 1.8f);
        var renderer = MinecraftClient.getInstance().getItemRenderer();
        World world = entity.getWorld();
        var model = renderer.getModel(stack, world, null, entity.getId());
        ItemEntityRenderer.renderStack(renderer, matrices, vertices, light, stack, model,
                model.hasDepth(), Random.create(entity.getId()));
        matrices.pop();
        ci.cancel();
    }
}

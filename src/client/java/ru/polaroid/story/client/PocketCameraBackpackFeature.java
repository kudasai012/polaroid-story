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
import org.joml.Quaternionf;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PocketInventoryAccess;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders the detailed camera-world model as a back-mounted pack while the
 * camera sits in one of the two pocket cells. Running as a FeatureRenderer
 * keeps it inside the player's body-yaw transform, and rotating by the torso
 * part makes it follow walking, turning and the sneaking lean automatically.
 */
public final class PocketCameraBackpackFeature extends FeatureRenderer<
        AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
    private static final Set<UUID> REMOTE_BACKPACKS = ConcurrentHashMap.newKeySet();

    public static void setRemoteBackpack(UUID playerId, boolean hasCamera) {
        if (playerId == null) return;
        if (hasCamera) REMOTE_BACKPACKS.add(playerId);
        else REMOTE_BACKPACKS.remove(playerId);
    }

    public static void clear() {
        REMOTE_BACKPACKS.clear();
    }

    public PocketCameraBackpackFeature(
            FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> context) {
        super(context);
    }

    @Override
    public void render(MatrixStack matrices, VertexConsumerProvider vertices, int light,
                       AbstractClientPlayerEntity player, float limbAngle, float limbDistance,
                       float tickDelta, float animationProgress, float headYaw, float headPitch) {
        if (player.isInvisible() || SleepCutsceneClient.isParticipant(player)) return;
        ItemStack camera = ItemStack.EMPTY;
        var pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int i = 0; i < pockets.size(); i++) {
            if (pockets.getStack(i).isOf(ModItems.CAMERA)) {
                camera = pockets.getStack(i);
                break;
            }
        }
        // Remote players don't have synced pocket inventory contents; use server sync.
        if (camera.isEmpty()) {
            MinecraftClient client = MinecraftClient.getInstance();
            boolean local = client.player != null && client.player.getUuid().equals(player.getUuid());
            if (!local && REMOTE_BACKPACKS.contains(player.getUuid())) {
                camera = new ItemStack(ModItems.CAMERA);
            }
        }
        if (camera.isEmpty()) return;

        matrices.push();
        try {
            // The feature matrix is already in player-model space: +Z points out of
            // the player's back, +Y points down the torso. Apply the body part's
            // own animation rotation (including the forward sneaking lean) first.
            getContextModel().body.rotate(matrices);
            // Player torso back plane: z = +2px (outer jacket layer +2.25px).
            // After FIXED scaling (0.65) the camera body spans about z -0.133..+0.208
            // from its origin, so z = 0.305 sits flush against the back with a tiny
            // skin-safe gap instead of clipping into the texture or floating away.
            matrices.translate(0.0, 0.40, 0.305);
            // Model space of the player has +Y pointing down the torso, while the
            // block camera geometry was authored with +Y up. Rotate around the
            // camera's own Z axis so the viewfinder ends up above the lens instead
            // of hanging upside down, then apply the slight size bump.
            matrices.multiply(new Quaternionf().rotationZ((float) Math.PI));
            // Slightly larger than the raw FIXED scale so the model reads clearly
            // on the back without looking oversized next to the torso.
            matrices.scale(1.12f, 1.12f, 1.12f);
            MinecraftClient.getInstance().getItemRenderer().renderItem(
                    player, camera, ModelTransformationMode.FIXED, false, matrices, vertices,
                    player.getWorld(), light, OverlayTexture.DEFAULT_UV, player.getId());
        } finally {
            matrices.pop();
        }
    }
}

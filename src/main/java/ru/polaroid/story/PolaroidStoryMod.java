package ru.polaroid.story;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import static net.minecraft.server.command.CommandManager.literal;
import net.minecraft.util.Identifier;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.network.PolaroidPackets;

public final class PolaroidStoryMod implements ModInitializer {
    public static final String MOD_ID = "polaroid_story";
    public static final Logger LOGGER = LoggerFactory.getLogger("PolaroidStory");

    @Override
    public void onInitialize() {
        ModItems.register();
        ModBlocks.register();
        PolaroidPackets.register();
        AlbumServer.registerEvents();
        StoryCampaign.registerEvents();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(literal("polaroid")
                        .then(literal("start")
                                .executes(context -> {
                                    var player = context.getSource().getPlayer();
                                    if (player == null) {
                                        context.getSource().sendError(Text.literal("Команду нужно выполнить от имени игрока."));
                                        return 0;
                                    }
                                    int result = StoryCampaign.start(player);
                                    if (result == 0) context.getSource().sendError(
                                            Text.literal("История уже началась или камера уже найдена."));
                                    return result;
                                }))
                        .then(literal("task")
                                .then(literal("sleep")
                                        .executes(context -> {
                                            var player = context.getSource().getPlayer();
                                            if (player == null) {
                                                context.getSource().sendError(Text.literal("Команду нужно выполнить от имени игрока."));
                                                return 0;
                                            }
                                            StoryCampaign.markCameraGrantedAndGiveItems(player);
                                            int result = AlbumServer.commandUnlockSleepTask(player);
                                            if (result > 0) {
                                                context.getSource().sendFeedback(
                                                        () -> Text.literal("Задание сна разблокировано! Проверь синюю редкую карточку на 1-й странице альбома. Выданы вещи мода и 2 кровати."),
                                                        true);
                                            }
                                            return result;
                                        })))
                        .then(literal("portfolio")
                        .then(literal("unlock").requires(source -> source.hasPermissionLevel(2))
                                .executes(context -> {
                                    int result = AlbumServer.commandSetPortfolioUnlocked(true);
                                    if (result > 0) context.getSource().sendFeedback(
                                            () -> Text.literal("Портфолио разблокировано. Достижение выдано."), true);
                                    return result;
                                }))
                        .then(literal("lock").requires(source -> source.hasPermissionLevel(2))
                                .executes(context -> {
                                    int result = AlbumServer.commandSetPortfolioUnlocked(false);
                                    if (result > 0) context.getSource().sendFeedback(
                                            () -> Text.literal("Портфолио заблокировано."), true);
                                    return result;
                                })))));
        ServerPlayNetworking.registerGlobalReceiver(PolaroidPackets.C2S.ID,
                (packet, context) -> AlbumServer.handlePacket(packet, context.player()));
        LOGGER.info("Polaroid Story prototype initialized");
    }

    public static Identifier id(String path) {
        return Identifier.of(MOD_ID, path);
    }
}

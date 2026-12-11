package kr.meeor.femme.server;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import kr.meeor.femme.Tavern;

import java.util.Set;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

final class FemmeCommands {
    private static final Set<String> EFFECTS = Set.of("pink", "black", "glitch", "death", "draw", "multiplier");

    private FemmeCommands() {}

    static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, selection) -> dispatcher.register(literal("femme")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(literal("cancel")
                        .executes(context -> cancel(context.getSource(), context.getSource().getPlayerOrException()))
                        .then(argument("player", EntityArgument.player())
                                .executes(context -> cancel(context.getSource(), EntityArgument.getPlayer(context, "player")))))
                .then(literal("debug")
                        .requires(source -> FabricLoader.getInstance().isDevelopmentEnvironment())
                        .then(literal("glasses")
                                .then(argument("first", IntegerArgumentType.integer(-3, 9))
                                        .then(argument("second", IntegerArgumentType.integer(-3, 9))
                                                .then(argument("third", IntegerArgumentType.integer(-3, 9))
                                                        .executes(context -> changeTurn(context.getSource(), match ->
                                                                match.forceValues(
                                                                        IntegerArgumentType.getInteger(context, "first"),
                                                                        IntegerArgumentType.getInteger(context, "second"),
                                                                        IntegerArgumentType.getInteger(context, "third"))))))))
                        .then(literal("totals")
                                .then(argument("player", IntegerArgumentType.integer(0, 998))
                                        .then(argument("femme", IntegerArgumentType.integer(0, 2996))
                                                .executes(context -> changeTurn(context.getSource(), match ->
                                                        match.forceDrunk(
                                                                IntegerArgumentType.getInteger(context, "player"),
                                                                IntegerArgumentType.getInteger(context, "femme")))))))
                        .then(literal("multiplier")
                                .then(argument("value", IntegerArgumentType.integer(1, 3))
                                        .executes(context -> changeTurn(context.getSource(), match ->
                                                match.forceMultiplier(IntegerArgumentType.getInteger(context, "value"))))))
                        .then(literal("clip")
                                .then(argument("name", StringArgumentType.word())
                                        .executes(context -> preview(context.getSource(), StringArgumentType.getString(context, "name"), null))))
                        .then(literal("effect")
                                .then(argument("name", StringArgumentType.word())
                                        .executes(context -> preview(context.getSource(), null, StringArgumentType.getString(context, "name"))))))));
    }

    private static int cancel(CommandSourceStack source, ServerPlayer player) {
        if (!FemmeServer.stop(player)) return error(source, "해당 플레이어를 술집에서 복귀시키지 못했습니다.");
        source.sendSuccess(() -> Component.literal("술집 감금과 진행 중이던 연출을 종료했습니다."), false);
        return 1;
    }

    private static int changeTurn(CommandSourceStack source, java.util.function.Consumer<DrinkMatch> change) {
        ServerPlayer player = source.getPlayer();
        FemmeServer.Session session = isolatedSession(player);
        if (session == null || (session.phase != FemmeServer.Phase.WAIT_CUP_ACTION
                && session.phase != FemmeServer.Phase.WAIT_PLAYER_PICK)) {
            return error(source, "격리된 테스트 술집에서 잔 선택 대기 중에 사용할 수 있습니다.");
        }
        try {
            change.accept(session.match);
            FemmeServer.action(player, "sync", 0);
            return 1;
        } catch (IllegalStateException invalid) {
            return error(source, "현재 대결에 적용할 수 없는 값입니다.");
        }
    }

    private static int preview(CommandSourceStack source, String clip, String effect) {
        ServerPlayer player = source.getPlayer();
        FemmeServer.Session session = isolatedSession(player);
        if (session == null || session.phase != FemmeServer.Phase.BAR_FREE_ROAM) {
            return error(source, "격리된 테스트 술집의 자유 이동 상태에서 미리 볼 수 있습니다.");
        }
        if ((clip != null && !clip.matches("[a-z0-9_]{1,50}")) || (effect != null && !EFFECTS.contains(effect))) {
            return error(source, "유효하지 않은 미리보기 이름입니다.");
        }
        FemmeServer.debugPreview(player, session, clip, effect);
        return 1;
    }

    private static FemmeServer.Session isolatedSession(ServerPlayer player) {
        if (player == null || !Tavern.contains(player)) return null;
        return FemmeServer.current(player);
    }

    private static int error(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal(message));
        return 0;
    }
}

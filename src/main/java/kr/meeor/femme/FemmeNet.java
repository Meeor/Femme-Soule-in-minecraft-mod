package kr.meeor.femme;

import kr.meeor.femme.server.FemmeServer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.level.ServerPlayer;

public final class FemmeNet {
    private FemmeNet() {}

    public record State(String json) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(FemmeMod.id("state_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(24000), State::json, State::new);
        @Override public Type<State> type() { return TYPE; }
    }

    public record Action(String action, int value) implements CustomPacketPayload {
        public static final Type<Action> TYPE = new Type<>(FemmeMod.id("action_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Action> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(160), Action::action,
                        ByteBufCodecs.VAR_INT, Action::value, Action::new);
        @Override public Type<Action> type() { return TYPE; }
    }

    public record Notice(String text, double x, double y, double z) implements CustomPacketPayload {
        public static final Type<Notice> TYPE = new Type<>(FemmeMod.id("notice_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Notice> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(256), Notice::text,
                        ByteBufCodecs.DOUBLE, Notice::x, ByteBufCodecs.DOUBLE, Notice::y,
                        ByteBufCodecs.DOUBLE, Notice::z, Notice::new);
        @Override public Type<Notice> type() { return TYPE; }
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Notice.TYPE, Notice.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Action.TYPE, Action.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Action.TYPE, (packet, context) ->
                FemmeServer.action(context.player(), packet.action(), packet.value()));
    }

    public static boolean compatible(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, State.TYPE);
    }

    public static void send(ServerPlayer player, String json) {
        if (compatible(player)) ServerPlayNetworking.send(player, new State(json));
    }

    public static void notice(ServerPlayer player, String text) {
        if (ServerPlayNetworking.canSend(player, Notice.TYPE)) {
            ServerPlayNetworking.send(player, new Notice(text, player.getX(), player.getY(), player.getZ()));
        } else {
            player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(text)));
        }
    }
}

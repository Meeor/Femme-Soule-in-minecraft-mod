package kr.meeor.femme.server;

import net.minecraft.server.level.ServerPlayer;

/** Sets only the next draw and existing totals. Real input, drinking and death run normally. */
public final class MatchFixture {
    private MatchFixture() {}
    public static void drinks(ServerPlayer player,int playerTotal,int femmeTotal,int value) {
        drinks(player, playerTotal, femmeTotal, value, 1);
    }

    public static void drinks(ServerPlayer player,int playerTotal,int femmeTotal,int value,int multiplier) {
        var session = FemmeServer.current(player);
        if (session == null || session.phase != FemmeServer.Phase.WAIT_PLAYER_PICK
                && session.phase != FemmeServer.Phase.WAIT_CUP_ACTION) {
            throw new AssertionError("A seated match must be at the cup menu or awaiting the player's drink click");
        }
        session.match.forceValues(value,value,value);
        session.match.forceDrunk(playerTotal,femmeTotal);
        session.match.forceMultiplier(multiplier);
        FemmeServer.action(player,"sync",0);
    }

    public static void visibleHand(ServerPlayer player, int playerTotal, int femmeTotal, int first, int second, int third) {
        var session = FemmeServer.current(player);
        if (session == null || session.phase != FemmeServer.Phase.TURN_SETUP)
            throw new AssertionError("The preview hand must be seeded before it becomes visible");
        session.match.forceValues(first, second, third);
        session.match.forceDrunk(playerTotal, femmeTotal);
    }

    public static void eventHand(ServerPlayer player, int first, int second, int third) {
        var session = FemmeServer.current(player);
        if (session == null || session.phase != FemmeServer.Phase.EVENT_REVEAL || !session.match.effectRerollAvailable()) {
            throw new AssertionError("Expected a natural event before any glasses are visible");
        }
        session.match.forceValues(first, second, third);
    }

    public static void extendMotionPreview(ServerPlayer player, String clip, int ticks) {
        var session = FemmeServer.current(player);
        if (session == null || session.phase != FemmeServer.Phase.DEBUG_PREVIEW || !clip.equals(session.debugClip)) {
            throw new AssertionError("The native development preview did not launch " + clip);
        }
        session.phaseTicks = ticks;
        FemmeServer.action(player, "sync", 0);
    }

    public static void seekMotionSelection(ServerPlayer player, int phaseTick) {
        var session = FemmeServer.current(player);
        if (session == null || session.phase != FemmeServer.Phase.WAIT_PLAYER_PICK) {
            throw new AssertionError("A normal seated match must be awaiting the player's pick");
        }
        session.phaseTick = phaseTick;
        FemmeServer.action(player, "sync", 0);
    }
}

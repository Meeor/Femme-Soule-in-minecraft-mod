package kr.meeor.femme.client;

import java.util.ArrayList;
import java.util.List;
import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.Tavern;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Samples the authoritative gate after the ordinary server tick has moved the player. */
final class TavernEntranceChecks implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/entrance");
    private static final int GATE_ROW = 6;
    private static volatile TavernEntranceChecks active;

    static {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            TavernEntranceChecks check = active;
            if (check != null) check.sample(server);
        });
    }

    private final List<Crossing> visits = new ArrayList<>();
    private Crossing current;

    TavernEntranceChecks() {
        if (active != null) throw new AssertionError("Two entrance checks are active");
        active = this;
    }

    private void sample(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayers().stream().findFirst().orElse(null);
        if (player == null || !player.level().dimension().equals(Tavern.DIMENSION)) {
            current = null;
            return;
        }
        if (current == null) {
            var anchors = Tavern.anchors(player);
            var room = BlockPos.containing(anchors.get("tableX").getAsDouble(), anchors.get("tableY").getAsDouble(),
                    anchors.get("tableZ").getAsDouble());
            current = new Crossing(room.offset(0, 0, GATE_ROW), player.gameMode(), TavernPassChecks.Snapshot.of(player));
            visits.add(current);
        }
        if (current.closeTick >= 0) return;
        boolean open = clearOpening(player.level(), current.gate);
        double trailingEdge = player.getBoundingBox().maxZ;
        if (trailingEdge > current.gate.getZ()) {
            if (open) current.openSamples++;
            else current.closedTooEarly = true;
            return;
        }
        if (current.crossTick < 0) {
            current.crossTick = server.getTickCount();
            current.crossedEdge = trailingEdge;
        }
        if (!open) current.closeTick = server.getTickCount();
    }

    void verify(MinecraftServer server, int expectedVisits) {
        if (visits.size() != expectedVisits) throw new AssertionError("Unexpected entrances " + visits.size());
        Crossing crossing = visits.getLast();
        if (crossing.arrivalMode != GameType.SURVIVAL || crossing.openSamples < 2 || crossing.closedTooEarly || crossing.crossTick < 0
                || crossing.closeTick != crossing.crossTick || !crossing.gate.equals(visits.getFirst().gate)) {
            throw new AssertionError("Entrance did not open for passage and seal on the full-player crossing tick: "
                    + crossing + "; visits=" + visits.size());
        }
        assertClosed(server);
        LOGGER.info("Passage {} used the same open gate for {} server ticks, then sealed the wall on tick {} with player trailing edge {}",
                expectedVisits, crossing.openSamples, crossing.closeTick, crossing.crossedEdge);
    }

    void verifyPassOnArrival(int visit, InteractionHand hand) {
        Crossing crossing = visits.get(visit - 1);
        crossing.arrivalPasses.verify(FemmeMod.HELL_PASS, hand, false, "first authoritative tick in corridor, visit " + visit);
        LOGGER.info("Passage {} consumed only the {} Hell Pass by the first corridor tick, leaving the reserve", visit, hand);
    }

    void assertClosed(MinecraftServer server) {
        ServerLevel level = server.getLevel(Tavern.DIMENSION);
        BlockPos gate = visits.getLast().gate;
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 3; y++) {
                BlockPos block = gate.offset(x, y, 0);
                var center = Vec3.atCenterOf(block);
                var hit = level.clip(new ClipContext(center.add(0, 0, -1), center.add(0, 0, 1),
                        ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, server.getPlayerList().getPlayers().getFirst()));
                if (!(hit instanceof BlockHitResult collision) || hit.getType() != HitResult.Type.BLOCK
                        || !collision.getBlockPos().equals(block)) {
                    throw new AssertionError("Sealed entrance lane did not collide at " + block + ": " + hit);
                }
            }
        }
    }

    private static boolean clearOpening(ServerLevel level, BlockPos gate) {
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 3; y++) {
                if (!level.getBlockState(gate.offset(x, y, 0)).isAir()) return false;
            }
        }
        return true;
    }

    @Override public void close() {
        active = null;
    }

    private static final class Crossing {
        final BlockPos gate;
        final GameType arrivalMode;
        final TavernPassChecks.Snapshot arrivalPasses;
        int openSamples;
        boolean closedTooEarly;
        int crossTick = -1;
        int closeTick = -1;
        double crossedEdge;

        Crossing(BlockPos gate, GameType arrivalMode, TavernPassChecks.Snapshot arrivalPasses) {
            this.gate = gate;
            this.arrivalMode = arrivalMode;
            this.arrivalPasses = arrivalPasses;
        }

        @Override public String toString() {
            return gate + " mode=" + arrivalMode + " open=" + openSamples + " premature=" + closedTooEarly
                    + " crossing=" + crossTick + " closed=" + closeTick;
        }
    }
}

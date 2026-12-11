package kr.meeor.femme.client;

import java.util.Set;
import kr.meeor.femme.Tavern;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class TavernDoorChecks {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/doors");
    private static final String RESTROOM = "화장실로 가는 문이다. 지금은 열리지 않는듯하다.";
    private static final String BEDROOM = "잠겨 있다.";

    private TavernDoorChecks() {
    }

    static void sideDoors(ClientGameTestContext test, TestSingleplayerContext world, Vec3 table) {
        Vec3 original = test.computeOnClient(mc -> mc.player.position());
        float yaw = test.computeOnClient(mc -> mc.player.getYRot());
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            assertSideBarrier(player, table, 3);
            assertSideBarrier(player, table, -3);
        });

        long restroom = approach(test, world, table, 3, RESTROOM);
        test.takeScreenshot("01e-restroom-caption");
        test.waitFor(mc -> FemmeClient.visibleNotice().isEmpty(), 180);
        test.waitTicks(12);
        require(notices(test) == restroom, "Restroom notice repeated while remaining beside the door");

        test.getInput().holdKeyFor(options -> options.keyDown, 12);
        test.waitFor(mc -> mc.player.getX() > table.x - 6.45, 35);
        test.getInput().holdKeyFor(options -> options.keyUp, 22);
        assertArrival(test, table, RESTROOM, restroom + 1);

        long bedroom = approach(test, world, table, -3, BEDROOM);
        test.takeScreenshot("01f-bedroom-caption");
        test.waitTicks(20);
        require(notices(test) == bedroom, "Bedroom notice repeated while remaining beside the door");

        long switchedBack = approach(test, world, table, 3, RESTROOM);
        require(switchedBack == bedroom + 1, "A return from the bedroom did not rearm the restroom notice");
        moveTo(test, world, original, yaw);
        test.waitFor(mc -> FemmeClient.visibleNotice().isEmpty(), 180);
        LOGGER.info("Both side doors have solid lower and upper barriers, each walking approach drew its own screen caption, "
                + "waiting stayed quiet, and retreating or switching doors rearmed the notice without entering an exit phase");
    }

    static void moveTo(ClientGameTestContext test, TestSingleplayerContext world, Vec3 point, float yaw) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            require(Tavern.contains(player) && player.teleportTo(player.level(), point.x, point.y, point.z,
                    Set.of(), yaw, 0, false), "Could not set the approach start outside door range");
        });
        test.waitFor(mc -> mc.player.position().distanceTo(point) <= .10, 55);
        test.waitTicks(3);
    }

    private static long approach(ClientGameTestContext test, TestSingleplayerContext world, Vec3 table, int z, String text) {
        long before = notices(test);
        moveTo(test, world, table.add(-6.18, 0, z), 90);
        require(notices(test) == before, "The side notice fired before walking into the door's proximity");
        test.getInput().holdKeyFor(options -> options.keyUp, 22);
        assertArrival(test, table, text, before + 1);
        return before + 1;
    }

    private static void assertArrival(ClientGameTestContext test, Vec3 table, String text, long sequence) {
        test.waitFor(mc -> text.equals(FemmeClient.visibleNotice()), 45);
        test.runOnClient(mc -> {
            double localX = mc.player.getX() - table.x;
            require(FemmeClient.noticeSequence() == sequence && "BAR_FREE_ROAM".equals(FemmeClient.snapshot().phase()),
                    "Approaching a side door repeated its cue or triggered the exit phase");
            require(Math.abs(localX + 7.20) < .13, "Walking into the side barrier did not stop at its collision face: " + localX);
            require(mc.options.chatVisibility().get() == ChatVisiblity.HIDDEN,
                    "Side caption regression must run with vanilla chat hidden");
        });
    }

    private static long notices(ClientGameTestContext test) {
        return test.computeOnClient(mc -> FemmeClient.noticeSequence());
    }

    private static void assertSideBarrier(ServerPlayer player, Vec3 table, int doorZ) {
        var level = player.level();
        for (double height : new double[]{.65, 1.65}) {
            var from = table.add(-6.7, height, doorZ);
            var to = table.add(-9.3, height, doorZ);
            BlockPos barrier = BlockPos.containing(table.add(-8, height, doorZ));
            var hit = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            require(level.getBlockState(barrier).is(Blocks.BARRIER) && hit.getBlockPos().equals(barrier),
                    "Side doorway is missing a full collision barrier at " + barrier + ": " + hit);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

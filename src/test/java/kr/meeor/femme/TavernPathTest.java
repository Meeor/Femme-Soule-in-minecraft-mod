package kr.meeor.femme;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TavernPathTest {
    private static final Vec3 TABLE = new Vec3(123.5, 64, -48.5);
    private static final Vec3 HOME = TABLE.add(0, 0, -0.80);
    private static final double ACTOR_RADIUS = 0.80;
    private static final Footprint LEFT_COUNTER = new Footprint(-6.5, -3.5, -0.5, 0.5);
    private static final Footprint RIGHT_COUNTER = new Footprint(-1.5, 6.5, -0.5, 0.5);
    private static final Footprint STOOL = new Footprint(-0.5, 0.5, 1.5, 2.5);

    @Test
    void escortBackKeepsOneBlockSpacingAndClearsCounterStoolAndWalls() {
        for (double x = 6.9; x <= 8.45; x += 0.155) {
            for (double z = 0.9; z <= 5.1; z += 0.12) {
                if (Math.hypot(x - 9, z - 3) >= 2.1) continue;
                Vec3 start = TABLE.add(x, 0, z);
                for (int step = 0; step <= 100; step++) {
                    double time = step / 100.0;
                    Vec3 player = TavernPath.back(start, TABLE, time);
                    Vec3 actor = TavernPath.backLeader(player, start, TABLE, time);
                    assertEquals(1, actor.subtract(player).horizontalDistance(), 1e-9);
                    assertClear(actor, LEFT_COUNTER, ACTOR_RADIUS);
                    assertClear(actor, RIGHT_COUNTER, ACTOR_RADIUS);
                    assertClear(actor, STOOL, ACTOR_RADIUS);
                    assertClear(player, STOOL, 0.30);
                    assertTrue(actor.x <= TABLE.x + 8.5 - ACTOR_RADIUS);
                    assertTrue(actor.z <= TABLE.z + 5.5 - ACTOR_RADIUS);
                }
                assertEquals(TABLE.add(0, 0, 3.55), TavernPath.back(start, TABLE, 1));
            }
        }
    }

    @Test
    void normalArrivalAvoidsStoolAndCrossesCounterOnlyThroughStaffOpening() {
        Vec3 forward = new Vec3(0, 0, -1);
        for (int step = 0; step <= 100; step++) {
            double t = step / 100.0;
            Vec3 player = TavernPath.corridor(TABLE, t);
            Vec3 actor = player.add(TavernPath.leadOffset(forward, TavernPath.corridorLeadSide(5.6 * t, 5.6)));
            assertClear(actor, STOOL, ACTOR_RADIUS);
        }

        Vec3 initialRoot = null;
        for (int step = 0; step <= 100; step++) {
            double seconds = step * TavernPath.ARRIVAL_RELEASE_SECONDS / 100.0;
            Vec3 player = TavernPath.arrive(TABLE, seconds / 4);
            Vec3 actor = player.add(TavernPath.leadOffset(forward, TavernPath.arrivalLeadSide(seconds)));
            assertEquals(1, actor.subtract(player).horizontalDistance(), 1e-9);
            assertClear(actor, STOOL, ACTOR_RADIUS);
            initialRoot = new Vec3(actor.x, TABLE.y, actor.z);
        }

        boolean crossedOpening = false;
        for (int step = 0; step <= 400; step++) {
            Vec3 sample = TavernPath.arrivalActor(initialRoot, TABLE, HOME, step / 400.0);
            assertClear(sample, STOOL, ACTOR_RADIUS);
            double x = sample.x - TABLE.x;
            double z = sample.z - TABLE.z;
            if (Math.abs(z) <= 0.5) {
                crossedOpening = true;
                assertEquals(-2.5, x, 1e-9);
            }
            if (Math.abs(x) <= 1e-9 && z < -0.5) {
                // Final straight settling section into the normal authored stance.
                assertTrue(z <= -0.80 + 1e-9);
            } else {
                assertClear(sample, LEFT_COUNTER, ACTOR_RADIUS);
                assertClear(sample, RIGHT_COUNTER, ACTOR_RADIUS);
            }
        }
        assertTrue(crossedOpening);
        assertEquals(HOME, TavernPath.arrivalActor(initialRoot, TABLE, HOME, 1));
    }

    private static void assertClear(Vec3 center, Footprint footprint, double radius) {
        double x = center.x - TABLE.x;
        double z = center.z - TABLE.z;
        assertTrue(footprint.distance(x, z) >= radius - 1e-9, () -> "Clipped footprint at " + x + ", " + z);
    }

    private record Footprint(double minX, double maxX, double minZ, double maxZ) {
        double distance(double x, double z) {
            double dx = Math.max(0, Math.max(minX - x, x - maxX));
            double dz = Math.max(0, Math.max(minZ - z, z - maxZ));
            return Math.hypot(dx, dz);
        }
    }
}


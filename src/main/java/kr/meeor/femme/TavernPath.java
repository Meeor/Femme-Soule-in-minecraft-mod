package kr.meeor.femme;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Scripted feet positions sampled by both the authoritative server and the local avatar. */
public final class TavernPath {
    public static final double GUIDE_BACK_TRAVEL_SECONDS = 3.5;
    public static final double ARRIVAL_RELEASE_SECONDS = 17 / 30.0;
    static final int ENTRANCE_Z = 6;
    private static final double STAFF_AISLE_X = -2.5;
    private static final double REAR_WALK_Z = -1.56;
    private static final double ARRIVAL_LEAD_SIDE = -.90;

    private TavernPath() {}
    private static double ease(double t) {
        t = Math.clamp(t,0,1);
        return t * t * (3 - 2 * t);
    }
    public static Vec3 depart(Player player,Vec3 start,float yaw,double t) {
        double angle = Math.toRadians(yaw);
        Vec3 direction = new Vec3(-Math.sin(angle),0,Math.cos(angle));
        AABB body = player.getBoundingBox().move(start.subtract(player.position()));
        double length = 0;
        for (int i=1;i<=8;i++) {
            double next = i * .125;
            AABB ahead = body.move(direction.scale(next));
            if (!player.level().noCollision(player,ahead) || player.level().noCollision(player,ahead.move(0,-.3,0))) break;
            length = next;
        }
        return start.add(direction.scale(length * ease(t)));
    }
    public static Vec3 corridor(Vec3 table,double t) {
        return table.add(0,0,24 - 20.3 * ease(t));
    }
    public static boolean clearedEntrance(Vec3 table, AABB body) {
        return body.maxZ <= table.z - .5 + ENTRANCE_Z;
    }
    public static Vec3 arrive(Vec3 table,double t) {
        return table.add(0, 0, 3.7 - 0.62 * ease(t / 0.78));
    }
    public static Vec3 back(Vec3 start,Vec3 table,double t) {
        Vec3 first = backFirstCorner(start, table);
        Vec3 second = table.add(3.1, 0, 3.62);
        Vec3 stop = table.add(0, 0, 3.55);
        double u = ease(t);
        double v = 1 - u;
        return start.scale(v * v * v).add(first.scale(3 * v * v * u))
                .add(second.scale(3 * v * u * u)).add(stop.scale(u * u * u));
    }

    private static Vec3 backFirstCorner(Vec3 start, Vec3 table) {
        return new Vec3(start.x - 2.45, table.y, table.z + 3.55);
    }

    public static Vec3 backDirection(Vec3 start, Vec3 table, double progress) {
        Vec3 first = backFirstCorner(start, table);
        Vec3 second = table.add(3.1, 0, 3.62);
        Vec3 stop = table.add(0, 0, 3.55);
        double t = ease(progress);
        double u = 1 - t;
        Vec3 direction = first.subtract(start).scale(u * u).add(second.subtract(first).scale(2 * u * t))
                .add(stop.subtract(second).scale(t * t));
        return direction.multiply(1, 0, 1).normalize();
    }

    public static Vec3 backLeader(Vec3 player, Vec3 start, Vec3 table, double progress) {
        Vec3 direction = backDirection(start, table, progress);
        double side = 0.14 - 0.38 * ease(progress / 0.36);
        return new Vec3(player.x, table.y, player.z).add(leadOffset(direction, side));
    }

    public static Vec3 leadOffset(Vec3 forward, double side) {
        Vec3 right = new Vec3(-forward.z, 0, forward.x);
        return forward.scale(Math.sqrt(1 - side * side)).add(right.scale(side));
    }

    public static double corridorLeadSide(double seconds, double duration) {
        return -.28 + (ARRIVAL_LEAD_SIDE + .28) * ease((seconds - (duration - 1.22)) / 1.22);
    }

    public static double arrivalLeadSide(double seconds) {
        return ARRIVAL_LEAD_SIDE - .02 * ease(seconds / ARRIVAL_RELEASE_SECONDS);
    }

    public static Vec3 arrivalActor(Vec3 start, Vec3 table, Vec3 home, double progress) {
        double laneX = table.x + STAFF_AISLE_X;
        double rearZ = table.z + REAR_WALK_Z;
        Vec3[] turns = {
                start,
                new Vec3(laneX, table.y, start.z),
                new Vec3(laneX, table.y, rearZ),
                new Vec3(home.x, table.y, rearZ),
                home
        };
        double length = 0;
        for (int i = 1; i < turns.length; i++) length += turns[i - 1].distanceTo(turns[i]);
        double distance = Math.clamp(progress, 0.0, 1.0) * length;
        for (int i = 1; i < turns.length; i++) {
            Vec3 before = turns[i - 1];
            Vec3 after = turns[i];
            double leg = before.distanceTo(after);
            if (leg > 0 && distance <= leg) return before.lerp(after, ease(distance / leg));
            distance -= leg;
        }
        return home;
    }
}

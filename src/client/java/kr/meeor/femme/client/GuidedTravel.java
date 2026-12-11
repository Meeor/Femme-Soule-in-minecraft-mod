package kr.meeor.femme.client;

import kr.meeor.femme.TavernPath;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

final class GuidedTravel {
    private GuidedTravel() {}
    static void tick(Minecraft client,FemmeSnapshot s) {
        if (s.anchors() == null || !s.source().has("pathX")) return;
        double t = s.seconds()*20 / Math.max(1,s.number("phaseTicks",1));
        var base = s.anchors().table();
        var record = s.source();
        Vec3 start = new Vec3(record.get("pathX").getAsDouble(),record.get("pathY").getAsDouble(),record.get("pathZ").getAsDouble());
        float yaw = record.get("pathYaw").getAsFloat();
        var player = client.player;
        boolean tavern = FemmeClient.tavern();
        Vec3 point = switch (s.phase()) {
            case "CORRIDOR_TRANSITION" -> tavern ? null : TavernPath.depart(player,start,yaw,t);
            case "CORRIDOR_TRAVEL" -> tavern ? TavernPath.corridor(base,t) : null;
            case "BAR_ARRIVAL" -> tavern ? TavernPath.arrive(base,t) : null;
            case "HAND_GUIDE_BACK" -> tavern ? TavernPath.back(start, base,
                    s.seconds() / TavernPath.GUIDE_BACK_TRAVEL_SECONDS) : null;
            default -> null;
        };
        if (point == null) return;
        player.setPos(point);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
    }
}

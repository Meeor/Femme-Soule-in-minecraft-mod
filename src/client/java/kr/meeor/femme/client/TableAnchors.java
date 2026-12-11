package kr.meeor.femme.client;

import com.google.gson.JsonObject;
import net.minecraft.world.phys.Vec3;

record TableAnchors(Vec3 table, Vec3 seat, Vec3 actor, Vec3 exit) {
    static final double CUP_SPACING = 0.52;
    static final double CUP_Z = -0.38;

    static TableAnchors read(JsonObject source) {
        return new TableAnchors(readPoint(source, "table"), readPoint(source, "seat"), readPoint(source, "actor"),
                source.has("exitX") ? readPoint(source, "exit") : null);
    }

    private static Vec3 readPoint(JsonObject source, String prefix) {
        if (!source.has(prefix + "X") || !source.has(prefix + "Y") || !source.has(prefix + "Z")) {
            throw new IllegalArgumentException("Missing anchor " + prefix);
        }
        return new Vec3(source.get(prefix + "X").getAsDouble(), source.get(prefix + "Y").getAsDouble(),
                source.get(prefix + "Z").getAsDouble());
    }

    Vec3 cupRow() {
        return point(0, 1, CUP_Z);
    }

    Vec3 cup(int slot) {
        return cupRow().add((slot - 1) * CUP_SPACING, 0, 0);
    }

    Vec3 scoreBoard(boolean player) {
        return point(player ? 1.02 : -1.02, 1.86, -0.25);
    }

    Vec3 point(double x, double y, double z) {
        return table.add(x, y, z);
    }
}


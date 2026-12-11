package kr.meeor.femme;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import kr.meeor.femme.server.FemmeServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Tavern {
    public static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, FemmeMod.id("tavern"));
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/tavern");
    private static final TicketType ARRIVAL_WARMUP = new TicketType(280,
            TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE | TicketType.FLAG_CAN_EXPIRE_IF_UNLOADED);
    private static final int Y = 64;
    private static final double RESPAWN_X = 4.15;
    private static final double RESPAWN_Z = 3.45;
    private static final float RESPAWN_YAW = 118;
    private static final float RESPAWN_PITCH = -3;
    static final int STOOL_Z = 2;
    private static final SavedDataType<Rooms> ROOMS = new SavedDataType<>(FemmeMod.id("rooms"), Rooms::new,
            Codec.STRING.listOf().xmap(Rooms::new, rooms -> List.copyOf(rooms.owners)), null);

    public enum Door {
        EXIT(9, 3, null),
        RESTROOM(-9, 3, "화장실로 가는 문이다. 지금은 열리지 않는듯하다."),
        FEMME_ROOM(-9, -3, "잠겨 있다.");

        final int x;
        final int z;
        final String notice;

        Door(int x, int z, String notice) {
            this.x = x;
            this.z = z;
            this.notice = notice;
        }
    }

    private static final class Rooms extends SavedData {
        final List<String> owners;
        final Map<String, Integer> slots = new HashMap<>();
        Rooms() { this(List.of()); }
        Rooms(List<String> data) {
            owners = new ArrayList<>(data);
            for (int i = 0; i < owners.size(); i++) slots.put(owners.get(i), i);
        }
        int assign(String uuid) {
            Integer slot = slots.get(uuid);
            if (slot != null) return slot;
            int next = owners.size();
            owners.add(uuid);
            slots.put(uuid, next);
            setDirty();
            return next;
        }
    }

    private Tavern() {}

    private record Room(ServerLevel level, BlockPos center) {
        Vec3 point(double x, double y, double z) {
            return new Vec3(center.getX() + .5 + x, Y + y, center.getZ() + .5 + z);
        }
        boolean move(ServerPlayer player, double x, double y, double z, float yaw, float pitch) {
            Vec3 p = point(x, y, z);
            return player.teleportTo(level, p.x, p.y, p.z, Set.of(), yaw, pitch, true);
        }
        void entrance(boolean open) {
            TavernBuilding.entrance(level, center, open);
        }
        List<ChunkPos> arrivalChunks() {
            ChunkPos room = ChunkPos.containing(center);
            int x = room.x(), z = room.z();
            // The shell spans three chunks. The corridor continues through two more.
            return List.of(new ChunkPos(x - 1, z), room, new ChunkPos(x + 1, z),
                    new ChunkPos(x, z + 1), new ChunkPos(x, z + 2));
        }
        void releaseArrival() {
            var chunks = level.getChunkSource();
            for (ChunkPos pos : arrivalChunks()) chunks.removeTicketWithRadius(ARRIVAL_WARMUP, pos, 0);
        }
    }

    private static Room room(ServerPlayer player, boolean create) {
        ServerLevel level = player.level().getServer().getLevel(DIMENSION);
        if (level == null) return null;
        Rooms rooms = level.getDataStorage().computeIfAbsent(ROOMS);
        String id = player.getUUID().toString();
        Integer slot = rooms.slots.get(id);
        if (slot == null) {
            if (!create) return null;
            slot = rooms.assign(id);
        }
        return new Room(level, new BlockPos(8 + slot % 256 * 1024, Y, 8 + slot / 256 * 1024));
    }

    public static boolean prepare(ServerPlayer player) {
        Room r = room(player, true);
        if (r == null) return false;
        long start = System.nanoTime();
        boolean changed = TavernBuilding.prepare(r.level, r.center);
        LOGGER.debug("Prepared tavern at {} in {} ms (changed layout: {})", r.center, elapsedMillis(start), changed);
        return true;
    }

    public static void warmArrival(ServerPlayer player) {
        Room r = room(player, false);
        if (r == null) return;
        var chunks = r.level.getChunkSource();
        for (ChunkPos pos : r.arrivalChunks()) chunks.addTicketWithRadius(ARRIVAL_WARMUP, pos, 0);
    }

    public static boolean enter(ServerPlayer player) {
        Room r = room(player, false);
        if (r == null) return false;
        long loaded = 0;
        if (LOGGER.isDebugEnabled()) {
            var chunks = r.level.getChunkSource();
            loaded = r.arrivalChunks().stream().filter(pos -> chunks.getChunkNow(pos.x(), pos.z()) != null).count();
        }
        long start = System.nanoTime();
        if (!r.move(player, 0, 0, 24, 180, 0)) return false;
        r.entrance(true);
        LOGGER.debug("Entered tavern at {} in {} ms with {}/5 route chunks already full", r.center, elapsedMillis(start), loaded);
        return true;
    }
    private static long elapsedMillis(long start) {
        return Math.round((System.nanoTime() - start) / 1_000_000.0);
    }
    public static boolean seat(ServerPlayer player) {
        Room r = room(player, false);
        return r != null && r.move(player, 0, .5, 1.65, 180, 8);
    }
    public static boolean roam(ServerPlayer player) {
        Room r = room(player, false);
        if (r == null || !r.move(player, RESPAWN_X, 0, RESPAWN_Z, RESPAWN_YAW, RESPAWN_PITCH)) return false;
        r.entrance(false);
        r.releaseArrival();
        return true;
    }
    public static TeleportTransition respawn(ServerPlayer player, TeleportTransition.PostTeleportTransition after) {
        Room r = room(player, false);
        if (r == null) return null;
        TavernBuilding.prepare(r.level, r.center);
        r.entrance(false);
        return new TeleportTransition(r.level, r.point(RESPAWN_X, 0, RESPAWN_Z), Vec3.ZERO, RESPAWN_YAW, RESPAWN_PITCH, after);
    }
    public static void guide(ServerPlayer player, double fraction) {
        Room r = room(player, false);
        if (r == null) return;
        Vec3 table = r.point(0, 0, 0);
        boolean wasClear = TavernPath.clearedEntrance(table, player.getBoundingBox());
        step(player, TavernPath.corridor(table, fraction));
        if (!wasClear && TavernPath.clearedEntrance(table, player.getBoundingBox())) r.entrance(false);
    }
    public static void arrive(ServerPlayer player,double fraction) {
        Room r = room(player, false);
        if (r == null) return;
        step(player,TavernPath.arrive(r.point(0,0,0),fraction));
        if (fraction >= 1) {
            r.entrance(false);
            r.releaseArrival();
        }
    }
    public static void approachTransition(ServerPlayer player,Vec3 start,float yaw,double fraction) {
        if (start != null) step(player,TavernPath.depart(player,start,yaw,fraction));
    }
    public static void guideBack(ServerPlayer player,Vec3 start,float yaw,double fraction) {
        Room r = room(player,false);
        if (r != null && start != null) step(player,TavernPath.back(start,r.point(0,0,0),fraction));
    }
    private static void step(ServerPlayer player,Vec3 position) {
        player.setPos(position);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
        player.level().getChunkSource().move(player);
    }
    public static boolean contains(ServerPlayer player) {
        if (player.level().dimension() != DIMENSION) return false;
        return contains(player, room(player, false));
    }
    private static boolean contains(ServerPlayer player, Room r) {
        if (r == null) return false;
        Vec3 d = player.position().subtract(r.point(0, 0, 0));
        return d.y >= -.5 && d.y <= 6 && ((Math.abs(d.x) <= 9 && d.z >= -5 && d.z <= 6)
                || (Math.abs(d.x) <= 2.6 && d.z >= 5 && d.z <= 25));
    }
    public static void closeEntrance(ServerPlayer player) {
        Room r = room(player, false);
        if (r != null) r.entrance(false);
    }
    public static boolean atExit(ServerPlayer player) {
        return nearDoor(player, Door.EXIT, false);
    }
    public static boolean nearDoor(ServerPlayer player, Door door, boolean wasNear) {
        if (player.level().dimension() != DIMENSION) return false;
        Room r = room(player, false);
        double range = wasNear ? 2.45 : 2.1;
        return contains(player, r) && player.position().distanceToSqr(r.point(door.x, 0, door.z)) < range * range;
    }
    public static void showDoorNotice(ServerPlayer player, Door door) {
        if (door.notice == null || player.level().dimension() != DIMENSION) return;
        Room r = room(player, false);
        if (!contains(player, r)) return;
        FemmeNet.notice(player, door.notice);
    }
    public static boolean nearTable(ServerPlayer player) {
        Room r = room(player, false);
        return contains(player) && player.position().distanceToSqr(r.point(0, .5, 1.65)) < 3.5 * 3.5;
    }

    public static boolean canSit(ServerPlayer player) {
        if (!contains(player)) return false;
        Room r = room(player, false);
        BlockPos stool = r.center.offset(0, 0, STOOL_Z);
        if (!r.level.getBlockState(stool).is(FemmeMod.STOOL)) return false;
        Vec3 eye = player.getEyePosition();
        var hit = player.level().clip(new ClipContext(eye, eye.add(player.getLookAngle().scale(4)),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(stool);
    }

    public static boolean canPick(ServerPlayer player, int slot) {
        if (slot < 0 || slot > 2 || !nearTable(player)) return false;
        Room r = room(player, false);
        Vec3 base = r.point((slot - 1) * .52, 1, -.38);
        Vec3 eye = player.getEyePosition().add(0, RoundTimeline.SEATED_EYE_Y, RoundTimeline.SEATED_EYE_Z);
        return aimed(player, eye, new AABB(base.x - .20, base.y - .03, base.z - .20,
                base.x + .20, base.y + .38, base.z + .20), 3.5);
    }
    public static boolean canGivePass(ServerPlayer player) {
        if (!contains(player)) return false;
        Vec3 base = room(player, false).point(0, 0, -.80);
        return aimed(player, player.getEyePosition(), new AABB(base.x - .60, base.y + .72, base.z - .4,
                base.x + .60, base.y + 2.57, base.z + .4), 4.2);
    }
    private static boolean aimed(ServerPlayer player, Vec3 start, AABB box, double reach) {
        Vec3 end = start.add(player.getLookAngle().scale(reach));
        var hit = box.clip(start, end);
        if (hit.isEmpty()) return false;
        var obstruction = player.level().clip(new net.minecraft.world.level.ClipContext(start, hit.get(),
                net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
        return obstruction.getType() == net.minecraft.world.phys.HitResult.Type.MISS
                || start.distanceToSqr(obstruction.getLocation()) + .002 >= start.distanceToSqr(hit.get());
    }
    public static JsonObject anchors(ServerPlayer player) {
        JsonObject json = new JsonObject();
        Room r = room(player, false);
        if (r == null) return json;
        json.addProperty("dimension", "femme:tavern");
        anchor(json,"table",r.point(0,0,0));
        anchor(json,"seat",r.point(0,.5,1.65));
        anchor(json,"actor",r.point(0,0,-.80));
        anchor(json,"exit",r.point(Door.EXIT.x,0,Door.EXIT.z));
        anchor(json,"wc",r.point(Door.RESTROOM.x,0,Door.RESTROOM.z));
        anchor(json,"room",r.point(Door.FEMME_ROOM.x,0,Door.FEMME_ROOM.z));
        return json;
    }
    private static void anchor(JsonObject json, String name, Vec3 p) {
        json.addProperty(name + "X",p.x);
        json.addProperty(name + "Y",p.y);
        json.addProperty(name + "Z",p.z);
    }
    public static void cleanup(ServerPlayer player) {
        Room r = room(player, false);
        if (r == null) return;
        r.entrance(false);
        r.releaseArrival();
    }
    static InteractionResult interact(ServerPlayer player, BlockPos pos, InteractionHand hand) {
        Room r = room(player, false);
        if (r == null) return InteractionResult.PASS;
        int x = pos.getX() - r.center.getX(), z = pos.getZ() - r.center.getZ();
        int y = pos.getY() - Y;
        if (x == 0 && y == 0 && z == STOOL_Z && r.level.getBlockState(pos).is(FemmeMod.STOOL)) {
            return FemmeServer.sit(player) ? InteractionResult.SUCCESS_SERVER : InteractionResult.FAIL;
        }
        if (x == Door.EXIT.x && z == Door.EXIT.z && (y == 0 || y == 1)) {
            FemmeServer.door(player);
            return InteractionResult.SUCCESS_SERVER;
        }
        if (player.getItemInHand(hand).is(FemmeMod.REBIRTH_PASS) && canGivePass(player))
            return FemmeServer.rebirth(player, hand) ? InteractionResult.SUCCESS_SERVER : InteractionResult.FAIL;
        return InteractionResult.PASS;
    }
}

package kr.meeor.femme;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;

/** All coordinates are relative to the top of the floor at the center of the bar. */
final class TavernBuilding {
    private static final BlockPos ROOM_MARKER = new BlockPos(-9, -2, -5);
    private static final BlockPos CORRIDOR_MARKER = new BlockPos(0, -2, 25);
    private static final BlockPos BOTTLE_SHELF_REVISION = new BlockPos(1, -2, -5);
    private static final BlockPos DOOR_RECESS_REVISION = new BlockPos(2, -2, -5);
    private static final BlockPos CONFINEMENT_REVISION = new BlockPos(3, -2, -5);
    private final ServerLevel level;
    private final BlockPos origin;
    private TavernBuilding(ServerLevel level, BlockPos origin) {
        this.level = level;
        this.origin = origin;
    }

    static boolean prepare(ServerLevel level, BlockPos origin) {
        // Readiness markers span the room and the far end of its corridor.
        boolean generated = level.getBlockState(origin.offset(ROOM_MARKER)).is(Blocks.LODESTONE)
                && level.getBlockState(origin.offset(CORRIDOR_MARKER)).is(Blocks.LODESTONE);
        boolean shelvesReady = generated && level.getBlockState(origin.offset(BOTTLE_SHELF_REVISION)).is(Blocks.GILDED_BLACKSTONE);
        boolean doorsReady = generated && level.getBlockState(origin.offset(DOOR_RECESS_REVISION)).is(Blocks.POLISHED_BLACKSTONE);
        boolean confinementReady = generated
                && level.getBlockState(origin.offset(CONFINEMENT_REVISION)).is(Blocks.POLISHED_BLACKSTONE_BRICKS);
        if (shelvesReady && doorsReady && confinementReady) return false;
        TavernBuilding hall = new TavernBuilding(level, origin);
        if (!generated) hall.shell();
        if (!shelvesReady) hall.windows();
        if (!doorsReady) {
            hall.doorRecess(-9, -3);
            hall.doorRecess(9, 3);
        }
        if (!generated) {
            hall.furniture();
            hall.corridor();
            hall.place(ROOM_MARKER, Blocks.LODESTONE);
            hall.place(CORRIDOR_MARKER, Blocks.LODESTONE);
        }
        if (!confinementReady) {
            hall.entrance(false);
            hall.barrier(Tavern.Door.RESTROOM);
            hall.barrier(Tavern.Door.FEMME_ROOM);
            hall.place(CONFINEMENT_REVISION, Blocks.POLISHED_BLACKSTONE_BRICKS);
        }
        hall.restoreCounterPassage();
        hall.place(BOTTLE_SHELF_REVISION, Blocks.GILDED_BLACKSTONE);
        hall.place(DOOR_RECESS_REVISION, Blocks.POLISHED_BLACKSTONE);
        return true;
    }

    static void entrance(ServerLevel level, BlockPos origin, boolean open) {
        new TavernBuilding(level, origin).entrance(open);
    }

    private void entrance(boolean open) {
        int z = TavernPath.ENTRANCE_Z;
        for (int x = -2; x <= 2; x++) {
            for (int y = 0; y <= 4; y++) {
                Block block;
                if (open) {
                    block = y == 4 ? Blocks.POLISHED_BLACKSTONE_BRICKS
                            : Math.abs(x) == 2 ? Blocks.NETHER_BRICKS : Blocks.AIR;
                } else {
                    block = x == 0 ? Blocks.STRIPPED_DARK_OAK_LOG : wall(y);
                }
                if (!level.getBlockState(origin.offset(x, y, z)).is(block)) place(x, y, z, block);
            }
        }
    }

    private void barrier(Tavern.Door door) {
        place(door.x + 1, 0, door.z, Blocks.BARRIER);
        place(door.x + 1, 1, door.z, Blocks.BARRIER);
    }

    private static Block wall(int y) {
        return y == 0 ? Blocks.CHISELED_POLISHED_BLACKSTONE
                : y == 1 ? Blocks.DARK_OAK_PLANKS : Blocks.RED_NETHER_BRICKS;
    }

    private void shell() {
        for (int x = -9; x <= 9; x++) {
            for (int z = -5; z <= 6; z++) {
                place(x,-1,z, ((x + z) & 1) == 0 ? Blocks.POLISHED_BLACKSTONE : Blocks.SMOOTH_QUARTZ);
                place(x,6,z, Blocks.DEEPSLATE_TILES);
                if (Math.abs(x) != 9 && z != -5 && z != 6) continue;
                for (int y = 0; y < 6; y++) {
                    place(x,y,z,wall(y));
                }
            }
            if ((x + 8) % 4 == 0) {
                for (int z = -5; z <= 6; z++) place(x,5,z, Blocks.DARK_OAK_WOOD);
                for (int y = 0; y <= 4; y++) {
                    place(x,y,-5,Blocks.POLISHED_BLACKSTONE_BRICKS);
                    place(x,y,6,Blocks.STRIPPED_DARK_OAK_LOG);
                }
            }
        }
        door(Tavern.Door.RESTROOM, Blocks.DARK_OAK_DOOR, Direction.EAST);
        door(Tavern.Door.FEMME_ROOM, Blocks.IRON_DOOR, Direction.EAST);
        door(Tavern.Door.EXIT, Blocks.IRON_DOOR, Direction.WEST);
    }

    private void door(Tavern.Door door, Block block, Direction face) {
        int x = door.x;
        int z = door.z;
        BlockState lower = block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,face);
        place(x,0,z, lower);
        place(x,1,z, lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,DoubleBlockHalf.UPPER));
        for (int side : new int[]{-1,1}) {
            for (int y = 0; y < 4; y++) place(x,y,z+side, Blocks.STRIPPED_DARK_OAK_LOG);
        }
        place(x,2,z, Blocks.CHISELED_POLISHED_BLACKSTONE);
        place(x,3,z, Blocks.RED_NETHER_BRICKS);
    }

    private void doorRecess(int doorX, int doorZ) {
        int outward = Integer.signum(doorX);
        int recess = doorX + outward;
        int backing = recess + outward;
        int outerWall = backing + outward;
        for (int z = doorZ - 1; z <= doorZ + 1; z++) {
            for (int y = -1; y <= 3; y++) {
                place(backing, y, z, Blocks.CONCRETE.black());
                place(outerWall, y, z, Blocks.DEEPSLATE_TILES);
                boolean cavity = z == doorZ && (y == 0 || y == 1);
                place(recess, y, z, cavity ? Blocks.AIR : Blocks.POLISHED_BLACKSTONE);
            }
        }
    }

    private void windows() {
        for (int x = -7; x <= 7; x++) {
            int dist = Math.abs(x);
            if (dist == 3 || dist == 4) continue;
            boolean edge = dist == 2 || dist == 5 || dist == 7;
            int top = dist == 0 ? 5 : edge ? 3 : 4;
            for (int y = 1; y <= top; y++) {
                place(x,y,-6, Blocks.PEARLESCENT_FROGLIGHT);
                place(x,y,-5, y == 1 || (y == 2 && edge) ? Blocks.STAINED_GLASS.magenta() : Blocks.STAINED_GLASS.pink());
                if (y < top && y <= 3) {
                    place(x,y,-4, FemmeMod.BOTTLE_SHELF);
                } else {
                    place(x,y,-4, Blocks.IRON_BARS.defaultBlockState().setValue(BlockStateProperties.NORTH,true));
                }
            }
        }
        for (int x : new int[]{-8, -4, -3, 3, 4, 8}) {
            for (int y = 1; y <= 4; y++) place(x, y, -4, Blocks.STRIPPED_DARK_OAK_LOG);
            place(x, 0, -4, Blocks.CHISELED_POLISHED_BLACKSTONE);
        }
        for (int x : new int[]{-6,2,6}) {
            place(x,5,-2,Blocks.IRON_CHAIN);
            place(x,4,-2,Blocks.LANTERN.defaultBlockState().setValue(BlockStateProperties.HANGING,true));
        }
    }

    private void furniture() {
        for (int x = -6; x <= 6; x++) {
            if (x == -3 || x == -2) continue;
            place(x,0,0, Math.abs(x) <= 1 ? FemmeMod.MAT_COUNTER :
                    x%3 == 0 ? Blocks.STRIPPED_DARK_OAK_WOOD : Blocks.DARK_OAK_PLANKS);
        }
        place(0,0,Tavern.STOOL_Z,FemmeMod.STOOL);
        place(-5,1,0,Blocks.BREWING_STAND);
        place(5,1,0,Blocks.LECTERN.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,Direction.WEST));
        for (int x : new int[]{-4,3}) place(x,1,0,Blocks.DYED_CANDLE.pink().defaultBlockState()
                .setValue(BlockStateProperties.CANDLES,x<0?2:3).setValue(BlockStateProperties.LIT,true));
        for (int x = 4; x <= 7; x++) {
            place(x,0,-3,Blocks.DARK_OAK_PLANKS);
            place(x,1,-3, (x%2 == 0) ? Blocks.BOOKSHELF : Blocks.FLOWER_POT);
        }
        for (int z : new int[]{-2,0,2}) {
            place(-9,3,z,Blocks.CHISELED_POLISHED_BLACKSTONE);
        }
    }

    private void restoreCounterPassage() {
        for (int x : new int[]{-3, -2}) {
            if (level.getBlockState(origin.offset(x, 1, 0)).is(Blocks.DYED_CANDLE.pink())) place(x, 1, 0, Blocks.AIR);
            BlockState bar = level.getBlockState(origin.offset(x, 0, 0));
            if (bar.is(Blocks.STRIPPED_DARK_OAK_WOOD) || bar.is(Blocks.DARK_OAK_PLANKS) || bar.is(FemmeMod.MAT_COUNTER)) {
                place(x, 0, 0, Blocks.AIR);
            }
        }
        BlockState seat = level.getBlockState(origin.offset(0, 0, Tavern.STOOL_Z));
        if (seat.isAir() || seat.is(Blocks.CRIMSON_SLAB)) place(0, 0, Tavern.STOOL_Z, FemmeMod.STOOL);
    }

    private void corridor() {
        for (int z = TavernPath.ENTRANCE_Z; z <= 25; z++) {
            for (int x = -2; x <= 2; x++) {
                place(x,-1,z, Math.abs(x) == 2 ? Blocks.POLISHED_BLACKSTONE : Blocks.DEEPSLATE_TILES);
                for (int y = 0; y < 4; y++) {
                    if (z == 25 || Math.abs(x) == 2) {
                        place(x,y,z, z%4 == 0 ? Blocks.CHISELED_POLISHED_BLACKSTONE : Blocks.NETHER_BRICKS);
                    } else if (z == TavernPath.ENTRANCE_Z) place(x,y,z,Blocks.AIR);
                }
                place(x,4,z,Blocks.POLISHED_BLACKSTONE_BRICKS);
            }
            if (z % 4 == 0 && z < 25) {
                for (int x : new int[]{-1,1}) {
                    place(x,2,z, Blocks.RED_NETHER_BRICK_STAIRS.defaultBlockState()
                            .setValue(BlockStateProperties.HALF,Half.TOP)
                            .setValue(BlockStateProperties.HORIZONTAL_FACING,x<0 ? Direction.WEST : Direction.EAST));
                    place(x,3,z,Blocks.DYED_CANDLE.pink().defaultBlockState().setValue(BlockStateProperties.LIT,true));
                }
            }
        }
    }
    private void place(BlockPos relative, Block block) {
        place(relative.getX(), relative.getY(), relative.getZ(), block);
    }
    private void place(int x,int y,int z,Block b) { place(x,y,z,b.defaultBlockState()); }
    private void place(int x,int y,int z,BlockState state) {
        level.setBlock(origin.offset(x,y,z),state,Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }
}

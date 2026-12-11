package kr.meeor.femme.client;

import kr.meeor.femme.FemmeMod;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

final class TavernPassChecks {
    private static final int RESERVE_SLOT = 9;

    private TavernPassChecks() {
    }

    static void stock(Player player, Item item, InteractionHand hand) {
        player.setItemInHand(hand, new ItemStack(item));
        player.setItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND,
                ItemStack.EMPTY);
        player.getInventory().setItem(RESERVE_SLOT, new ItemStack(item));
    }

    static void retireFixtureReserve(Player player, Item item) {
        ItemStack reserved = player.getInventory().getItem(RESERVE_SLOT);
        if (!reserved.is(item) || reserved.getCount() != 1) {
            throw new AssertionError("Expected exactly one fixture reserve before retiring it: " + reserved);
        }
        player.getInventory().setItem(RESERVE_SLOT, ItemStack.EMPTY);
    }

    static void verify(ClientGameTestContext test, TestSingleplayerContext world, Item item, InteractionHand hand,
                       boolean present, String moment) {
        test.runOnClient(mc -> Snapshot.of(mc.player).verify(item, hand, present, moment + " on client"));
        world.getServer().runOnServer(server -> Snapshot.of(server.getPlayerList().getPlayers().getFirst())
                .verify(item, hand, present, moment + " on server"));
    }

    static void awaitSpent(ClientGameTestContext test, TestSingleplayerContext world, Item item, InteractionHand hand, String moment) {
        test.waitFor(mc -> mc.player.getItemInHand(hand).isEmpty(), 45);
        verify(test, world, item, hand, false, moment);
    }

    static void verifyDoorNeedsNoRebirthPass(Player player) {
        Snapshot.of(player).verify(FemmeMod.HELL_PASS, InteractionHand.OFF_HAND, false, "door release and prior entry reserve");
        if (player.getInventory().contains(new ItemStack(FemmeMod.REBIRTH_PASS))) {
            throw new AssertionError("Ordinary door release must be exercised without any rebirth pass");
        }
    }

    record Snapshot(ItemStack main, ItemStack off, ItemStack reserve) {
        static Snapshot of(Player player) {
            return new Snapshot(player.getMainHandItem().copy(), player.getOffhandItem().copy(),
                    player.getInventory().getItem(RESERVE_SLOT).copy());
        }

        void verify(Item item, InteractionHand hand, boolean present, String moment) {
            ItemStack usedHand = hand == InteractionHand.MAIN_HAND ? main : off;
            ItemStack otherHand = hand == InteractionHand.MAIN_HAND ? off : main;
            boolean handMatches = present ? usedHand.is(item) && usedHand.getCount() == 1 : usedHand.isEmpty();
            if (!handMatches || !otherHand.isEmpty() || !reserve.is(item) || reserve.getCount() != 1) {
                throw new AssertionError(moment + " expected " + (present ? "one pass in " : "an empty ") + hand
                        + " and an unchanged reserve: " + this);
            }
        }
    }
}

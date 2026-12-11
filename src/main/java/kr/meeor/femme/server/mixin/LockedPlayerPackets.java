package kr.meeor.femme.server.mixin;

import kr.meeor.femme.server.FemmeServer;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Enforce on the server the interaction restrictions shown by the client. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class LockedPlayerPackets {
    @Shadow public ServerPlayer player;

    @Inject(method = {"handleMovePlayer", "handleMoveVehicle", "handlePlayerInput"}, at = @At("HEAD"), cancellable = true)
    private void femme$freezeMovement(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && FemmeServer.locked(player)) ci.cancel();
    }

    @Inject(method = {
            "handleUseItem", "handleUseItemOn", "handleInteract", "handleAttack", "handlePunch",
            "handlePlayerAction", "handlePlayerCommand", "handleSetCarriedItem", "handleContainerClick",
            "handleContainerButtonClick", "handleContainerSlotStateChanged", "handleSetCreativeModeSlot",
            "handlePickItemFromBlock", "handlePickItemFromEntity", "handlePlayerAbilities", "handleChangeGameMode",
            "handleBundleItemSelectedPacket", "handlePlaceRecipe", "handleEditBook"
    }, at = @At("HEAD"), cancellable = true)
    private void femme$preventInteraction(CallbackInfo ci) {
        if (player.level().getServer().isSameThread() && (FemmeServer.locked(player) || FemmeServer.seated(player))) {
            ci.cancel();
        }
    }
}

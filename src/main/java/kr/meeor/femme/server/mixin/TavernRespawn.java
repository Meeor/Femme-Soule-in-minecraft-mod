package kr.meeor.femme.server.mixin;

import kr.meeor.femme.server.FemmeServer;

import kr.meeor.femme.Tavern;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Resolve a confined player's death respawn before checking their original bed or anchor. */
@Mixin(ServerPlayer.class)
public abstract class TavernRespawn {
    @Inject(method = "findRespawnPositionAndUseSpawnBlock", at = @At("HEAD"), cancellable = true)
    private void femme$respawnInTavern(boolean consumeSpawnBlock, TeleportTransition.PostTeleportTransition after,
                                      CallbackInfoReturnable<TeleportTransition> callback) {
        ServerPlayer player = (ServerPlayer) (Object) this;
        if (consumeSpawnBlock && FemmeServer.confined(player)) {
            TeleportTransition arrival = Tavern.respawn(player, after);
            if (arrival != null) callback.setReturnValue(arrival);
        }
    }
}

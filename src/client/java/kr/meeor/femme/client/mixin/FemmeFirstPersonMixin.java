package kr.meeor.femme.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import kr.meeor.femme.client.ClientPresentation;
import kr.meeor.femme.client.FemmeClient;
import kr.meeor.femme.model.FemmeSceneRenderer;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class FemmeFirstPersonMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
    private void femme$submitSceneHands(float partialTick, PoseStack stack, SubmitNodeCollector collector,
                                        PlayerRenderState player, FirstPersonHandsAndItemsRenderState hands, CallbackInfo callback) {
        if (FemmeSceneRenderer.submitFirstPerson(partialTick, stack, collector, player)) {
            ClientPresentation.markPassageHandSubmitted();
            callback.cancel();
        } else if (FemmeClient.blocksInteraction()) {
            callback.cancel();
        }
    }
}

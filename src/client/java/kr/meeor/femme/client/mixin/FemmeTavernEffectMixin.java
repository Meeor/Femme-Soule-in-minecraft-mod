package kr.meeor.femme.client.mixin;

import java.util.ArrayList;
import java.util.List;
import kr.meeor.femme.client.ClientPresentation;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(GameRenderer.class)
abstract class FemmeTavernEffectMixin {
    @ModifyVariable(method = "preparePostEffects", at = @At("HEAD"), argsOnly = true)
    private List<Identifier> femme$distortTavernEdges(List<Identifier> incoming) {
        Identifier effect = ClientPresentation.tavernDistortion();
        if (effect == null || incoming.contains(effect)) return incoming;
        List<Identifier> effects = new ArrayList<>(incoming);
        effects.add(effect);
        return effects;
    }
}


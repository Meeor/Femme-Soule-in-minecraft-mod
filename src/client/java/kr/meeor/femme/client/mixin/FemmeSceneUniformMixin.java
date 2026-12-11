package kr.meeor.femme.client.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import kr.meeor.femme.client.ClientPresentation;
import net.minecraft.client.renderer.PostPass;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Map;

@Mixin(PostPass.class)
abstract class FemmeSceneUniformMixin {
    @Shadow @Final private Map<String,GpuBuffer> customUniforms;
    @Unique private GpuBuffer femme$frame;

    @Inject(method="<init>",at=@At("RETURN"))
    private void femme$ownDynamicBuffer(CallbackInfo ci) {
        GpuBuffer initial = customUniforms.get("FemmeTavernFrame");
        if (initial == null) return;
        femme$frame = RenderSystem.getDevice().createBuffer(() -> "Femme tavern scene",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,initial.size());
        customUniforms.put("FemmeTavernFrame",femme$frame);
        initial.close();
    }

    @Inject(method="addToFrame",at=@At("HEAD"))
    private void femme$updateFrame(CallbackInfo ci) {
        if (femme$frame == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var data = stack.malloc(ClientPresentation.SCENE_UNIFORM_BYTES);
            ClientPresentation.writeScene(data);
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(femme$frame.slice(),data.flip());
        }
    }
}

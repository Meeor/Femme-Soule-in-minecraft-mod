package kr.meeor.femme.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import kr.meeor.femme.FemmeMod;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import org.joml.Matrix3x2f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Animates the passage around the last rendered guide and hand while the world is unavailable. */
final class PassageFrame {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/passage");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
            .withLocation(FemmeMod.id("pipeline/passage_loading"))
            .withVertexShader(FemmeMod.id("core/passage_loading"))
            .withFragmentShader(FemmeMod.id("core/passage_loading"))
            .withBindGroupLayout(BindGroupLayouts.SAMPLER1)
            .build());
    private TextureTarget image;
    private TextureTarget warmupTarget;
    private String confinement = "";
    private String warmedConfinement = "";
    private String capturedPhase;
    private double capturedSeconds;
    private boolean captureFailed;
    private boolean loggedDraw;

    void capture(RenderTarget source, FemmeSnapshot state) {
        String scope = state.text("confinementId", "");
        if (scope.isEmpty() || source.getColorTexture() == null || source.width <= 0 || source.height <= 0) return;
        if (!confinement.equals(scope)) {
            clear();
            confinement = scope;
        }
        if (captureFailed) return;

        TextureTarget next = image;
        try {
            var format = source.getColorTexture().getFormat();
            var depth = source.getDepthTexture();
            var depthFormat = depth == null ? null : depth.getFormat();
            if (next == null || next.width != source.width || next.height != source.height
                    || next.getColorTexture().getFormat() != format
                    || (next.getDepthTexture() == null ? null : next.getDepthTexture().getFormat()) != depthFormat) {
                next = new TextureTarget("Femme dimension passage", source.width, source.height, format, depthFormat);
            }
            next.copyColorFrom(source);
            if (depth != null) next.copyDepthFrom(source);
        } catch (RuntimeException failure) {
            if (next != null && next != image) next.destroyBuffers();
            captureFailed = true;
            LOGGER.warn("Could not copy the guide framebuffer", failure);
            return;
        }
        if (image != null && next != image) image.destroyBuffers();
        image = next;
        capturedPhase = state.phase();
        capturedSeconds = state.seconds();
    }

    boolean available(FemmeSnapshot state) {
        return image != null && confinement.equals(state.text("confinementId", ""));
    }

    boolean draw(GuiGraphicsExtractor gui, FemmeSnapshot state, boolean loadingScreen, long passageStartNanos) {
        if (!available(state)) return false;
        int width = gui.guiWidth();
        int height = gui.guiHeight();
        if (width <= 0 || height <= 0) return false;
        float aspectRatio = width * (float) image.height / (height * (float) image.width);
        float halfU = .5f * Math.min(1, aspectRatio);
        float halfV = .5f * Math.min(1, 1 / aspectRatio);
        float u0 = .5f - halfU;
        float u1 = .5f + halfU;
        float v0 = .5f + halfV;
        float v1 = .5f - halfV;
        if (image.getDepthTextureView() != null && RenderSystem.getCompiledPipelineNullable(PIPELINE) != null) {
            extract(gui, image, width, height, u0, u1, v0, v1, animationColor(passageStartNanos, 255));
        } else {
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            gui.blit(image.getColorTextureView(), sampler, 0, 0, width, height, u0, u1, v0, v1);
        }
        if (!loggedDraw) {
            LOGGER.info("Bridging {} at {}s ({}×{}) into {} on {}", capturedPhase, capturedSeconds,
                    image.width, image.height, state.phase(), loadingScreen ? "the native loading screen" : "the world HUD");
            loggedDraw = true;
        }
        return true;
    }

    static int animationColor(long passageStartNanos, int opacity) {
        long millis = passageStartNanos == 0 ? 0 : (System.nanoTime() - passageStartNanos) / 1_000_000L;
        return 0xff000000 | ((int) millis & 0xffff) << 8 | opacity;
    }

    void warmup(GuiGraphicsExtractor gui, FemmeSnapshot state) {
        String scope = state.text("confinementId", "");
        if (scope.isEmpty() || warmedConfinement.equals(scope)) return;
        warmedConfinement = scope;
        if (RenderSystem.getCompiledPipelineNullable(PIPELINE) == null) return;
        // Issue a transparent draw so the backend also prepares its GUI attachment pipeline.
        warmupTarget = new TextureTarget("Femme passage warmup", 1, 1, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                warmupTarget.getColorTexture(), new Vector4f(), warmupTarget.getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
        extract(gui, warmupTarget, 1, 1, 0, 1, 1, 0, animationColor(0, 0));
    }

    void finishWarmupFrame() {
        if (warmupTarget != null) {
            warmupTarget.destroyBuffers();
            warmupTarget = null;
        }
    }

    private static void extract(GuiGraphicsExtractor gui, TextureTarget target, int width, int height,
                                float u0, float u1, float v0, float v1, int color) {
        var samplers = RenderSystem.getSamplerCache();
        var textures = TextureSetup.doubleTexture(target.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR),
                target.getDepthTextureView(), samplers.getClampToEdge(FilterMode.NEAREST));
        gui.guiRenderState.addBlitToCurrentLayer(new BlitRenderState(PIPELINE, textures, new Matrix3x2f(gui.pose()),
                0, 0, width, height, u0, u1, v0, v1, color, null));
    }

    void clear() {
        if (image != null) {
            image.destroyBuffers();
            image = null;
        }
        confinement = "";
        captureFailed = false;
        loggedDraw = false;
    }
}

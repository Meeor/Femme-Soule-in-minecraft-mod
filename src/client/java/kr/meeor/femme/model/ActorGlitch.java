package kr.meeor.femme.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/** Clips the posed actor to perspective-correct horizontal strips before moving them sideways. */
final class ActorGlitch {
    private static final int BAND_RADIUS = 34;
    private static final int VERTEX_SIZE = 5;
    private static final int MAGENTA = 0xFF437F;
    private static final int CYAN = 0x4AE9ED;

    private ActorGlitch() { }

    static void submit(FemmeRig rig, Matrix4f[] joints, Matrix4f world, PoseStack stack,
                       OrderedSubmitNodeCollector collector, Quaternionfc camera, double clock,
                       float amount, int light, boolean pink) {
        Frame frame = new Frame(world, camera, clock, amount);
        for (int material = 0; material < rig.materials.length; material++) {
            int texture = material;
            collector.submitCustomGeometry(stack, (pink ? rig.pinkMaterials : rig.materials)[material],
                (pose, consumer) -> emitMaterial(frame, rig, joints, world, texture, pose, consumer, light, false));
            collector.submitCustomGeometry(stack, rig.echoMaterials[material],
                (pose, consumer) -> emitMaterial(frame, rig, joints, world, texture, pose, consumer, LightCoordsUtil.FULL_BRIGHT, true));
        }
    }

    private static void emitMaterial(Frame frame, FemmeRig rig, Matrix4f[] joints, Matrix4f world, int material,
                                     PoseStack.Pose pose, VertexConsumer consumer, int light, boolean echo) {
        Raster raster = new Raster(frame, pose, consumer, light, echo);
        for (FemmeRig.Mesh mesh : rig.meshes) {
            if (mesh.material() == material && rig.visible(mesh.bone())) {
                raster.draw(new Matrix4f(world).mul(joints[mesh.bone()]), mesh.vertices());
            }
        }
    }

    private record Strip(boolean visible, float shift, int echoAlpha, float echoOffset) { }

    private static final class Frame {
        final Vector3f forward;
        final Vector3f up;
        final Vector3f right;
        final float center;
        final float step;
        final Strip[] strips = new Strip[2 * BAND_RADIUS + 1];

        Frame(Matrix4f world, Quaternionfc camera, double clock, float intensity) {
            forward = camera.transform(new Vector3f(0, 0, -1));
            up = camera.transform(new Vector3f(0, 1, 0));
            right = camera.transform(new Vector3f(1, 0, 0));
            Vector3f pivot = world.getTranslation(new Vector3f()).add(0, 0.98F, 0);
            float depth = Math.max(0.48F, forward.dot(pivot));
            center = up.dot(pivot) / depth;
            step = 0.071F / depth;
            float removal = 0.96F * ease((intensity - 0.40F) / 0.60F);
            float finalFade = 1 - ease((intensity - 0.91F) / 0.09F);
            int tick = (int) (long) Math.floor(clock * 24);
            for (int band = -BAND_RADIUS; band <= BAND_RADIUS; band++) {
                int seed = band * 0x6d2b79f5 ^ tick * 0x9e3779b9;
                float selector = noise(seed);
                boolean torn = selector < 0.14F + 0.62F * intensity;
                boolean visible = noise(seed ^ 0x3ba4d1c7) >= removal;
                float lateral = 2 * noise(seed ^ 0x698cd2b3) - 1;
                float shift = torn ? Math.copySign(0.009F + (0.019F + 0.25F * intensity * intensity) * Math.abs(lateral), lateral) : 0;
                int alpha = torn && (visible || selector < 0.30F)
                    ? Math.round((20 + 48 * intensity) * finalFade * (0.58F + 0.42F * noise(seed ^ 0xe34f78a5))) : 0;
                strips[band + BAND_RADIUS] = new Strip(visible, shift, alpha, 0.022F + 0.073F * intensity);
            }
        }

        int band(float screenSlope) {
            return Math.clamp((int) Math.floor((screenSlope - center) / step), -BAND_RADIUS, BAND_RADIUS);
        }

        private static float ease(float value) {
            float t = Math.clamp(value, 0, 1);
            return t * t * (3 - 2 * t);
        }

        private static float noise(int value) {
            value ^= value >>> 16;
            value *= 0x7feb352d;
            value ^= value >>> 15;
            value *= 0x846ca68b;
            value ^= value >>> 16;
            return (value & 0xffffff) / 16777216.0F;
        }
    }

    private static final class Raster {
        final Frame frame;
        final PoseStack.Pose pose;
        final VertexConsumer output;
        final int light;
        final boolean echo;
        final float[] quad = new float[4 * VERTEX_SIZE];
        final float[] lower = new float[8 * VERTEX_SIZE];
        final float[] upper = new float[8 * VERTEX_SIZE];
        final Matrix3f normals = new Matrix3f();
        final Vector3f position = new Vector3f();
        final Vector3f normal = new Vector3f();

        Raster(Frame frame, PoseStack.Pose pose, VertexConsumer output, int light, boolean echo) {
            this.frame = frame;
            this.pose = pose;
            this.output = output;
            this.light = light;
            this.echo = echo;
        }

        void draw(Matrix4f model, float[] vertices) {
            model.normal(normals);
            for (int vertex = 0; vertex < vertices.length; vertex += 32) {
                int lowBand = BAND_RADIUS;
                int highBand = -BAND_RADIUS;
                for (int n = 0; n < 4; n++) {
                    int from = vertex + n * 8;
                    int to = n * VERTEX_SIZE;
                    model.transformPosition(vertices[from], vertices[from + 1], vertices[from + 2], position);
                    quad[to] = position.x;
                    quad[to + 1] = position.y;
                    quad[to + 2] = position.z;
                    quad[to + 3] = vertices[from + 6];
                    quad[to + 4] = vertices[from + 7];
                    int band = frame.band(frame.up.dot(position) / Math.max(0.012F, frame.forward.dot(position)));
                    lowBand = Math.min(lowBand, band);
                    highBand = Math.max(highBand, band);
                }
                normals.transform(vertices[vertex + 3], vertices[vertex + 4], vertices[vertex + 5], normal).normalize();
                for (int band = lowBand; band <= highBand; band++) {
                    Strip strip = frame.strips[band + BAND_RADIUS];
                    if (echo ? strip.echoAlpha() == 0 : !strip.visible()) {
                        continue;
                    }
                    float[] polygon = quad;
                    int count = 4;
                    if (band != lowBand) {
                        count = clip(polygon, count, lower, frame.center + band * frame.step, true);
                        polygon = lower;
                    }
                    if (count >= 3 && band != highBand) {
                        count = clip(polygon, count, upper, frame.center + (band + 1) * frame.step, false);
                        polygon = upper;
                    }
                    if (count >= 3) {
                        drawStrip(strip, polygon, count);
                    }
                }
            }
        }

        private int clip(float[] source, int count, float[] target, float slope, boolean above) {
            int result = 0;
            int previous = (count - 1) * VERTEX_SIZE;
            float before = classify(source, previous, slope);
            boolean insideBefore = above ? before >= 0 : before <= 0;
            for (int index = 0; index < count * VERTEX_SIZE; index += VERTEX_SIZE) {
                float current = classify(source, index, slope);
                boolean inside = above ? current >= 0 : current <= 0;
                if (inside != insideBefore) {
                    float t = before / (before - current);
                    for (int channel = 0; channel < VERTEX_SIZE; channel++) {
                        float start = source[previous + channel];
                        target[result + channel] = start + (source[index + channel] - start) * t;
                    }
                    result += VERTEX_SIZE;
                }
                if (inside) {
                    System.arraycopy(source, index, target, result, VERTEX_SIZE);
                    result += VERTEX_SIZE;
                }
                previous = index;
                before = current;
                insideBefore = inside;
            }
            return result / VERTEX_SIZE;
        }

        private float classify(float[] points, int i, float slope) {
            float x = points[i];
            float y = points[i + 1];
            float z = points[i + 2];
            return frame.up.dot(x, y, z) - slope * frame.forward.dot(x, y, z);
        }

        private void drawStrip(Strip strip, float[] polygon, int count) {
            if (echo) {
                int alpha = strip.echoAlpha() << 24;
                emitPolygon(polygon, count, strip.shift() - strip.echoOffset(), -0.011F, alpha | MAGENTA);
                emitPolygon(polygon, count, strip.shift() + strip.echoOffset(), -0.014F, alpha | CYAN);
            } else {
                emitPolygon(polygon, count, strip.shift(), 0, 0xFFFFFFFF);
            }
        }

        private void emitPolygon(float[] polygon, int count, float shift, float toward, int tint) {
            float x = frame.right.x * shift + frame.forward.x * toward;
            float y = frame.right.y * shift + frame.forward.y * toward;
            float z = frame.right.z * shift + frame.forward.z * toward;
            if (count == 4) {
                for (int i = 0; i < count; i++) emitVertex(polygon, i, x, y, z, tint);
                return;
            }
            // Quads match the RenderType; duplicating one vertex leaves a single fan triangle.
            for (int i = 1; i < count - 1; i++) {
                emitVertex(polygon, 0, x, y, z, tint);
                emitVertex(polygon, i, x, y, z, tint);
                emitVertex(polygon, i + 1, x, y, z, tint);
                emitVertex(polygon, i + 1, x, y, z, tint);
            }
        }

        private void emitVertex(float[] polygon, int vertex, float x, float y, float z, int tint) {
            int i = vertex * VERTEX_SIZE;
            output.addVertex(pose, polygon[i] + x, polygon[i + 1] + y, polygon[i + 2] + z)
                .setColor(tint).setUv(polygon[i + 3], polygon[i + 4])
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, normal);
        }
    }
}

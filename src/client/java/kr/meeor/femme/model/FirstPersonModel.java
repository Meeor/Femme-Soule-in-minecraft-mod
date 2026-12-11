package kr.meeor.femme.model;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

final class FirstPersonModel {
    static final float UNIT = 1F / 16;
    private static final float UPPER = 6.3F;
    private static final float FOREARM = 5.7F;
    private static final int[][] CORNERS = {{6, 4, 0, 2}, {7, 5, 4, 6}, {3, 1, 5, 7}, {2, 0, 1, 3}, {2, 3, 7, 6}, {1, 0, 4, 5}};
    private static final int[][] NORMALS = {{0, 0, -1}, {1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};
    private static final ArmQuads WIDE = new ArmQuads(false);
    private static final ArmQuads SLIM = new ArmQuads(true);
    private static volatile double guideGap = Double.NaN;

    private FirstPersonModel() { }

    static void submit(FemmeRig player, Matrix4f[] poses, FemmeSceneRenderer.GlassParts glass, FemmeRig card, String clip, double time, PoseStack stack,
                       SubmitNodeCollector collector, PlayerRenderState state, Vec3 worldGrip, Matrix4f passContact) {
        Matrix4f upper = poses[player.index("Player_Right_Upper")];
        Matrix4f elbow = poses[player.index("Player_Right_Forearm")];
        Matrix4f hand = poses[player.index("Player_Right_Hand")];
        float link = linkAmount(clip, (float) time * 30);
        guideGap = Double.NaN;
        if (worldGrip != null && link > 0) {
            Matrix4f palm = poses[player.index("Player_Right_Palm_Socket")];
            guideGap = connect(upper, elbow, hand, palm, worldGrip, link);
        }

        boolean slim = state.avatarRenderState.skin.model() == PlayerModelType.SLIM;
        boolean sleeve = state.avatarRenderState.showRightSleeve;
        ArmQuads geometry = slim ? SLIM : WIDE;
        var skin = RenderTypes.entityCutout(state.avatarRenderState.skin.body().texturePath());
        Matrix4f view = new Matrix4f().scale(UNIT);
        Matrix4f upperView = new Matrix4f(view).mul(upper);
        Matrix4f elbowView = new Matrix4f(view).mul(elbow);
        Matrix4f handView = new Matrix4f(view).mul(hand);
        int light = LightCoordsUtil.pack(13, 15);
        collector.submitCustomGeometry(stack, skin, (pose, output) -> {
            FemmeSceneRenderer.emit(output, pose, upperView, geometry.upper(), light, 0xFFFFFFFF);
            FemmeSceneRenderer.emit(output, pose, elbowView, geometry.lower(), light, 0xFFFFFFFF);
            FemmeSceneRenderer.emit(output, pose, handView, geometry.hand(), light, 0xFFFFFFFF);
            if (sleeve) {
                FemmeSceneRenderer.emit(output, pose, upperView, geometry.sleeveUpper(), light, 0xFFFFFFFF);
                FemmeSceneRenderer.emit(output, pose, elbowView, geometry.sleeveLower(), light, 0xFFFFFFFF);
            }
        });
        if (FemmeSceneRenderer.playerHoldingCup(clip, time)) {
            Matrix4f prop = poses[player.index("Prop_Glass")];
            float fill = 1 - ease(((float) time * 30 - 45) / 17);
            FemmeSceneRenderer.drawGlass(glass, new Matrix4f(view).mul(prop), stack, collector, light, 0xFFFFFFFF, fill);
        }
        if (clip.equals("player_pass_offer") && time < 18.0 / 30.0) {
            Matrix4f prop = new Matrix4f(view).mul(poses[player.index("Prop_Rebirth_Pass")]);
            if (passContact != null) {
                float blend = ease((float) ((time * 30.0 - 11) / 7));
                Vector3f position = prop.getTranslation(new Vector3f()).lerp(passContact.getTranslation(new Vector3f()), blend);
                Quaternionf basis = prop.getUnnormalizedRotation(new Quaternionf()).normalize()
                    .slerp(passContact.getUnnormalizedRotation(new Quaternionf()).normalize(), blend);
                prop.translation(position).rotate(basis).scale(UNIT + (FemmeSceneRenderer.MODEL_UNIT - UNIT) * blend);
            }
            FemmeSceneRenderer.drawPass(card, prop, stack, collector, light);
        }
    }

    static Matrix4f glassInWorld(FemmeRig player, double time, Quaternionfc cameraOrientation) {
        return new Matrix4f().rotation(cameraOrientation).mul(glassInView(player, time));
    }

    static Matrix4f glassInView(FemmeRig player, double time) {
        Matrix4f prop = player.pose("player_drink", time)[player.index("Prop_Glass")];
        return new Matrix4f().scale(UNIT).mul(prop);
    }

    static double guideGap() {
        return guideGap;
    }

    private static float linkAmount(String clip, float frame) {
        return switch (clip) {
            case "player_hand_offer" -> ease((frame - 23) / 7);
            case "player_hand_lead_walk", "player_hand_lead_hurry" -> 1;
            case "player_hand_release" -> 1 - ease((frame - 17) / 18);
            case "player_pass_offer" -> ease((frame - 10) / 8) * (1 - ease((frame - 18) / 15));
            default -> 0;
        };
    }

    private static float ease(float t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double connect(Matrix4f upper, Matrix4f elbow, Matrix4f hand, Matrix4f palm, Vec3 target, float weight) {
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        Vec3 relative = target.subtract(camera.position());
        Vector3f cameraPoint = new Vector3f((float) relative.x, (float) relative.y, (float) relative.z);
        camera.rotation().transformInverse(cameraPoint).div(UNIT);
        Vector3f origin = upper.getTranslation(new Vector3f());
        Vector3f wrist = hand.getTranslation(new Vector3f());
        Vector3f palmOffset = palm.getTranslation(new Vector3f()).sub(wrist);
        Vector3f desiredWrist = new Vector3f(cameraPoint).sub(palmOffset);
        Vector3f at = new Vector3f(wrist).lerp(desiredWrist, weight);
        Vector3f line = new Vector3f(at).sub(origin);
        float distance = line.length();
        if (distance < 0.1F) {
            return wrist.distance(desiredWrist) * UNIT;
        }
        Vector3f direction = line.div(distance);
        float length = Math.clamp(distance, Math.abs(UPPER - FOREARM) + 0.02F, UPPER + FOREARM - 0.02F);
        Vector3f side = new Vector3f(1.2F, -0.7F, 0.18F);
        side.fma(-side.dot(direction), direction);
        if (side.lengthSquared() < 0.01F) {
            side.set(0, 1, 0).fma(-direction.y, direction);
        }
        side.normalize();
        float project = (UPPER * UPPER - FOREARM * FOREARM + length * length) / (2 * length);
        float bend = (float) Math.sqrt(Math.max(0, UPPER * UPPER - project * project));
        Vector3f pivot = new Vector3f(origin).fma(project, direction).fma(bend, side);
        Vector3f hinge = new Vector3f(direction).cross(side).normalize();
        at.set(origin).fma(length, direction);
        orient(upper, origin, new Vector3f(origin).sub(pivot).normalize(), hinge);
        orient(elbow, pivot, new Vector3f(pivot).sub(at).normalize(), hinge);
        hand.setTranslation(at);
        return at.distance(desiredWrist) * UNIT;
    }

    private static void orient(Matrix4f matrix, Vector3f origin, Vector3f up, Vector3f across) {
        Vector3f front = new Vector3f(across).cross(up).normalize();
        matrix.set(across.x, across.y, across.z, 0, up.x, up.y, up.z, 0, front.x, front.y, front.z, 0,
            origin.x, origin.y, origin.z, 1);
    }

    private static float[] box(boolean slim, boolean sleeve, float length, int from, int to) {
        int width = slim ? 3 : 4;
        float inflate = sleeve ? 0.21F : 0;
        float half = width / 2F + inflate;
        float depth = 2 + inflate;
        float front = 44;
        float east = front + width;
        float back = east + 4;
        float textureRow = sleeve ? 36 : 20;
        float v1 = textureRow + from;
        float v2 = textureRow + to;
        float[][] pixels = {{front, v1, east, v2}, {east, v1, back, v2}, {back, v1, back + width, v2},
            {40, v1, front, v2}, {front, textureRow - 4, east, textureRow}, {east, textureRow - 4, east + width, textureRow}};
        float[] vertices = new float[6 * 4 * 8];
        int index = 0;
        for (int face = 0; face < CORNERS.length; face++) {
            for (int vertex = 0; vertex < 4; vertex++) {
                int corner = CORNERS[face][vertex];
                vertices[index++] = (corner & 4) == 0 ? -half : half;
                vertices[index++] = (corner & 2) == 0 ? -length - inflate : inflate;
                vertices[index++] = (corner & 1) == 0 ? -depth : depth;
                for (int normal : NORMALS[face]) {
                    vertices[index++] = normal;
                }
                vertices[index++] = (pixels[face][vertex < 2 ? 0 : 2] + (vertex < 2 ? 0.01F : -0.01F)) / 64;
                boolean top = vertex == 0 || vertex == 3;
                vertices[index++] = (pixels[face][top ? 1 : 3] + (top ? 0.01F : -0.01F)) / 64;
            }
        }
        return vertices;
    }

    private record ArmQuads(float[] upper, float[] lower, float[] hand, float[] sleeveUpper, float[] sleeveLower) {
        ArmQuads(boolean slim) {
            this(box(slim, false, UPPER, 0, 6), box(slim, false, FOREARM, 6, 11), box(slim, false, 1.7F, 11, 12),
                box(slim, true, UPPER, 0, 6), box(slim, true, FOREARM, 6, 11));
        }
    }
}

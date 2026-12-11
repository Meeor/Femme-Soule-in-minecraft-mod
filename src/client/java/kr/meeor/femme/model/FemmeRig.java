package kr.meeor.femme.model;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector3f;

final class FemmeRig {
    private static final int MAGIC = 0x464d5231;
    private static final float RAD = (float) (Math.PI / 180.0);
    private final Bone[] bones;
    private final Map<String, Integer> indexes;
    private final Map<String, Clip> clips;
    final RenderType[] materials;
    final RenderType[] pinkMaterials;
    final RenderType[] echoMaterials;
    final Mesh[] meshes;
    final double impactSeconds;

    private FemmeRig(DataInputStream input, boolean actor) throws IOException {
        if (input.readInt() != MAGIC) {
            throw new IOException("Invalid Femme model header");
        }
        impactSeconds = input.readFloat();
        materials = new RenderType[count(input, 64)];
        pinkMaterials = actor ? new RenderType[materials.length] : materials;
        echoMaterials = actor ? new RenderType[materials.length] : materials;
        for (int i = 0; i < materials.length; i++) {
            String path = input.readUTF();
            Identifier texture = Identifier.fromNamespaceAndPath("femme", path);
            materials[i] = input.readBoolean() ? RenderTypes.entityTranslucent(texture) : RenderTypes.entityCutout(texture);
            if (actor) {
                Identifier pink = Identifier.fromNamespaceAndPath("femme", path.replace(".png", "_pink.png"));
                pinkMaterials[i] = RenderTypes.entityCutout(pink);
                Identifier echo = Identifier.fromNamespaceAndPath("femme", path.replace(".png", "_echo.png"));
                echoMaterials[i] = RenderTypes.entityTranslucentCull(echo);
            }
        }
        indexes = new HashMap<>();
        bones = new Bone[count(input, 1_024)];
        for (int i = 0; i < bones.length; i++) {
            String name = input.readUTF();
            int parent = input.readInt();
            if (parent < -1 || parent >= i || indexes.put(name, i) != null) {
                throw new IOException("Invalid parent or duplicate bone " + name);
            }
            Vector3f pivot = vector(input);
            Vector3f rest = vector(input);
            boolean visible = input.readBoolean() && (parent < 0 || bones[parent].visible());
            Vector3f local = parent < 0 ? new Vector3f(pivot) : new Vector3f(pivot).sub(bones[parent].pivot());
            bones[i] = new Bone(parent, pivot, local, rest, visible);
        }
        meshes = new Mesh[count(input, 8_192)];
        for (int i = 0; i < meshes.length; i++) {
            int bone = index(input, bones.length);
            int material = index(input, materials.length);
            int vertices = count(input, 200_000);
            if (vertices % 4 != 0) {
                throw new IOException("A Femme mesh contains an incomplete quad");
            }
            float[] data = new float[vertices * 8];
            for (int v = 0; v < data.length; v++) {
                data[v] = input.readFloat();
            }
            meshes[i] = new Mesh(bone, material, data);
        }
        clips = new HashMap<>();
        int clipCount = count(input, 256);
        for (int i = 0; i < clipCount; i++) {
            String name = input.readUTF();
            float seconds = input.readFloat();
            boolean loop = input.readBoolean();
            Track[] tracks = new Track[count(input, bones.length * 3)];
            for (int channel = 0; channel < tracks.length; channel++) {
                int bone = index(input, bones.length);
                int axis = input.readUnsignedByte();
                if (axis > 2) {
                    throw new IOException("Invalid Femme animation channel");
                }
                Key[] keys = new Key[count(input, 10_000)];
                if (keys.length == 0) {
                    throw new IOException("Femme track contains no keyframes");
                }
                for (int k = 0; k < keys.length; k++) {
                    keys[k] = new Key(input.readFloat(), input.readBoolean(), vector(input));
                }
                tracks[channel] = new Track(bone * 9 + axis * 3, keys);
            }
            clips.put(name, new Clip(seconds, loop, tracks));
        }
    }

    static FemmeRig load(String name) throws IOException {
        String path = "/assets/femme/models/runtime/" + name + ".fmr.gz";
        try (InputStream resource = FemmeRig.class.getResourceAsStream(path)) {
            if (resource == null) {
                throw new IOException("Missing model resource " + path);
            }
            try (DataInputStream input = new DataInputStream(new GZIPInputStream(resource))) {
                return new FemmeRig(input, name.equals("femme"));
            }
        }
    }

    int index(String name) {
        return indexes.getOrDefault(name, -1);
    }

    boolean visible(int bone) {
        return bones[bone].visible();
    }

    double duration(String name) {
        Clip clip = clips.get(name);
        return clip == null ? 0 : clip.seconds();
    }

    void rotateHead(Matrix4f[] poses, float pitch, float yaw) {
        int head = index("Motion_Head");
        if (head < 0) {
            return;
        }
        Matrix4f before = poses[head];
        Matrix4f adjustment = new Matrix4f(before).rotateY(yaw * RAD).rotateX(pitch * RAD)
            .mul(new Matrix4f(before).invert());
        for (int index = head; index < bones.length; index++) {
            int ancestor = index;
            while (ancestor > head) {
                ancestor = bones[ancestor].parent();
            }
            if (ancestor == head) {
                poses[index] = new Matrix4f(adjustment).mul(poses[index]);
            }
        }
    }

    Matrix4f[] pose(String name, double seconds) {
        return matrices(channels(name, seconds));
    }

    Matrix4f[] pose(String name, double seconds, String previous, double previousTime, float blend) {
        float[] target = channels(name, seconds);
        if (previous != null && blend < 1) {
            float[] source = channels(previous, previousTime);
            for (int i = 0; i < target.length; i++) {
                float difference = target[i] - source[i];
                if (i % 9 >= 3 && i % 9 < 6) {
                    difference -= 360 * (float) Math.floor((difference + 180) / 360);
                }
                target[i] = source[i] + difference * blend;
            }
        }
        return matrices(target);
    }

    private float[] channels(String name, double seconds) {
        float[] channels = new float[bones.length * 9];
        for (int i = 0; i < bones.length; i++) {
            channels[i * 9 + 6] = 1;
            channels[i * 9 + 7] = 1;
            channels[i * 9 + 8] = 1;
        }
        Clip clip = clips.get(name);
        if (clip != null && clip.seconds() > 0) {
            float time = (float) (clip.loop() ? Math.max(0, seconds) % clip.seconds() : Math.clamp(seconds, 0, clip.seconds()));
            for (Track track : clip.tracks()) {
                track.sample(time, channels);
            }
        }
        return channels;
    }

    private Matrix4f[] matrices(float[] channels) {
        Matrix4f[] poses = new Matrix4f[bones.length];
        for (int i = 0; i < bones.length; i++) {
            Bone bone = bones[i];
            Vector3f pivot = bone.local();
            Vector3f rest = bone.rest();
            Matrix4f parent = bone.parent() < 0 ? new Matrix4f() : new Matrix4f(poses[bone.parent()]);
            int c = i * 9;
            poses[i] = parent.translate(pivot.x + channels[c], pivot.y + channels[c + 1], pivot.z + channels[c + 2])
                .rotateZYX((rest.z + channels[c + 5]) * RAD, (rest.y + channels[c + 4]) * RAD, (rest.x + channels[c + 3]) * RAD)
                .scale(channels[c + 6], channels[c + 7], channels[c + 8]);
        }
        return poses;
    }

    private static int count(DataInputStream input, int max) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > max) {
            throw new IOException("Femme asset count outside the format limit");
        }
        return count;
    }

    private static int index(DataInputStream input, int limit) throws IOException {
        return count(input, limit - 1);
    }

    private static Vector3f vector(DataInputStream input) throws IOException {
        return new Vector3f(input.readFloat(), input.readFloat(), input.readFloat());
    }

    record Mesh(int bone, int material, float[] vertices) { }
    private record Bone(int parent, Vector3f pivot, Vector3f local, Vector3f rest, boolean visible) { }
    private record Clip(float seconds, boolean loop, Track[] tracks) { }
    private record Key(float seconds, boolean step, Vector3f value) { }

    private record Track(int index, Key[] keys) {
        void sample(float time, float[] out) {
            int low = 0;
            int high = keys.length - 1;
            while (high - low > 1) {
                int mid = (high + low) >>> 1;
                if (keys[mid].seconds() <= time) {
                    low = mid;
                } else {
                    high = mid;
                }
            }
            Key first = keys[low];
            Key second = keys[high];
            Vector3f a = first.value();
            Vector3f b = second.value();
            float t = low == high || (first.step() && time < second.seconds()) ? 0
                : Math.clamp((time - first.seconds()) / (second.seconds() - first.seconds()), 0, 1);
            out[index] = a.x + (b.x - a.x) * t;
            out[index + 1] = a.y + (b.y - a.y) * t;
            out[index + 2] = a.z + (b.z - a.z) * t;
        }
    }
}

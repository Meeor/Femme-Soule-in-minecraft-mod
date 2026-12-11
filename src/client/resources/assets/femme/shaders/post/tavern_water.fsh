#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:globals.glsl>

uniform sampler2D InSampler;
uniform sampler2D SceneDepthSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

layout(std140) uniform SamplerInfo {
    vec2 OutSize;
    vec2 InSize;
    vec2 SceneDepthSize;
};

layout(std140) uniform FemmeWater {
    float Amplitude;
};
layout(std140) uniform FemmeTavernFrame {
    vec4 Cue;
    vec4 Mood;
    vec4 Passage;
    vec4 RoomEye;
    mat4 InvViewProjection;
};

#include <femme:passage_color.glsl>
#include <femme:arched_light.glsl>

float foregroundAt(vec2 uv) {
    // Reverse Z with the 26.3 near plane at 0.05 blocks. Preserve the arm and the actor one block ahead.
    return smoothstep(.018,.031,texture(SceneDepthSampler,uv).r);
}

void main() {
    // Prime the driver and render targets during the summons, before the first visible warp.
    if (Passage.y == 0. && Passage.x == 0.) {
        fragColor = texture(InSampler, texCoord);
        return;
    }
    vec2 fromCenter = texCoord - vec2(0.5);
    vec2 aspect = vec2(InSize.x / max(InSize.y, 1.0), 1.0);
    float distanceToCenter = length(fromCenter * aspect);
    float edgeWeight = .10 + .90*smoothstep(.10,.67,distanceToCenter);
    float time = Passage.w;
    vec2 wave = vec2(
        sin(texCoord.y*12. + texCoord.x*3. + time*1.35) + .25*sin(texCoord.y*23.-time*.88),
        .78*cos(texCoord.x*11. - texCoord.y*3. - time*1.05)
    );
    vec2 texel = 0.5 / max(InSize, vec2(1.0));
    vec2 p = fromCenter * aspect;
    float gate = Passage.x;
    float waveFront = sin(length(p)*22.-gate*10.+Passage.z*.7);
    vec2 offset = Amplitude * Passage.y * Mood.x * (1.0 + 0.4 * Mood.y) * edgeWeight * wave / aspect;
    offset += fromCenter * waveFront * .11 * gate * Cue.w;
    vec2 uv = clamp(texCoord + offset,texel,1.-texel);
    vec3 color = texture(InSampler,uv).rgb;
    vec2 lightUv = uv;
    float foreground = 0.;
    if (gate>.001) {
        float protect = smoothstep(0.,.12,gate);
        foreground = protect * foregroundAt(texCoord);
        // Reject displaced silhouette samples too, so they cannot echo into the moving background.
        float fixedPixel = max(foreground,protect*foregroundAt(uv));
        color = mix(color,texture(InSampler,texCoord).rgb,fixedPixel);
        lightUv = mix(uv,texCoord,fixedPixel);
    }
    if (Passage.y > .5)
        color = lightTavern(color,lightUv,texture(SceneDepthSampler,lightUv).r,time);
    float edge = smoothstep(.25,1.05,length(fromCenter * vec2(1.45,1.)) * 1.8);
    color *= 1.0 - edge * (.12 + .32 * Mood.w);
    color += vec3(.048,.004,.030) * edge * (1. + Mood.z * Cue.w);
    if (gate>.001) {
        float envelope = smoothstep(.02,1.,gate*(.86+.30*smoothstep(.08,.75,length(p))));
        envelope = mix(envelope,1.,smoothstep(.90,.995,gate));
        color = mix(color,passageColor(p,Passage.z),envelope*(1.-foreground));
    }
    if (Cue.x >= 0.0 && Cue.x < 1.60) {
        float radius = length(fromCenter * aspect) / length(vec2(.5) * aspect);
        float front = smoothstep(0.0,1.0,(Cue.x-.10)/1.50);
        float pink = Cue.x < .10 ? smoothstep(0.,.10,Cue.x) : smoothstep(front*1.12-.12,front*1.12,radius);
        color = mix(color,vec3(1.,.82,.90),pink * Cue.w);
    }
    color = mix(color,vec3(.51,.042,.13),Cue.y);
    fragColor = vec4(mix(color,vec3(0),Cue.z),1.);
}


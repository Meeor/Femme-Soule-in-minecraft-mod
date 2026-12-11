#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

layout(location = 0) in vec2 texCoord;
layout(location = 1) flat in vec4 passageParameters;
layout(location = 0) out vec4 fragColor;

#include <femme:passage_color.glsl>

float foregroundAt(vec2 uv) {
    // Match the near-pixel protection of the live 26.3 reverse-Z post effect.
    return smoothstep(.018,.031,texture(Sampler1,uv).r);
}

void main() {
    float millis = dot(round(passageParameters.rg*255.),vec2(256.,1.));
    float time = millis * .001;
    vec2 size = vec2(textureSize(Sampler0,0));
    vec2 fromCenter = texCoord - .5;
    vec2 p = fromCenter * vec2(size.x / max(size.y,1.), 1.);
    vec2 texel = .5 / max(size,vec2(1.));
    float wave = sin(length(p)*22.-10.+time*.7);
    vec2 movingUv = clamp(texCoord + fromCenter*wave*.11,texel,1.-texel);
    float foreground = foregroundAt(texCoord);
    float fixedPixel = max(foreground,foregroundAt(movingUv));
    vec3 scene = mix(texture(Sampler0,movingUv).rgb,texture(Sampler0,texCoord).rgb,fixedPixel);
    float edge = smoothstep(.25,1.05,length(fromCenter*vec2(1.45,1.))*1.8);
    scene = scene*(1.-edge*.12) + vec3(.048,.004,.030)*edge;
    fragColor = vec4(mix(passageColor(p,time),scene,foreground),passageParameters.b);
}

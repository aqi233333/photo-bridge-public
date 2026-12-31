#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform sampler2D uLut;
uniform sampler2D uT;
uniform int uDehazeOk;
uniform vec3 uA;
uniform float uStrength;
uniform ivec2 uSmallSize;

out vec4 fragColor;

float toneMap(float x, int channel) {
    float f = clamp(x, 0.0, 1.0) * 2047.0;
    int i = min(int(f), 2046);
    float t = f - float(i);
    return texelFetch(uLut, ivec2(i, channel), 0).r * (1.0 - t) +
           texelFetch(uLut, ivec2(i + 1, channel), 0).r * t;
}

vec3 applyDehaze(vec3 c, float t) {
    float tt = max(t, 0.12);
    float k = clamp(uStrength, 0.0, 1.0);
    vec3 v = clamp((c - uA) / tt + uA, 0.0, 1.0);
    v = max(v, c * 0.30);
    return c + (v - c) * k;
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 s = texelFetch(source, p, 0);
    vec3 c = s.rgb;
    if (uDehazeOk != 0) {
        float t = sampleSmall(uT, vec2(p) + 0.5, 4.0, vec2(uSmallSize));
        c = applyDehaze(c, t);
    }
    c = vec3(toneMap(c.r, 0), toneMap(c.g, 1), toneMap(c.b, 2));
    fragColor = vec4(to8(c) / 255.0, s.a);
}

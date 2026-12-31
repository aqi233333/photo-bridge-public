#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform int uRadius;
uniform float uInvR;
uniform float uMix;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(source, 0);
    vec4 c0 = texelFetch(source, p, 0);
    float y0 = luma709(c0.rgb);
    vec3 acc = vec3(0.0);
    float sw = 0.0;
    for (int dy = -2; dy <= 2; ++dy) {
        for (int dx = -2; dx <= 2; ++dx) {
            if (abs(dy) > uRadius || abs(dx) > uRadius) continue;
            vec3 v = texelFetch(source, clamp(p + ivec2(dx, dy), ivec2(0), size - 1), 0).rgb;
            float d = luma709(v) - y0;
            float w = exp(-d * d * uInvR);
            acc += v * w;
            sw += w;
        }
    }
    vec3 den = acc / max(sw, 1e-6);
    fragColor = vec4(to8(c0.rgb + (den - c0.rgb) * uMix) / 255.0, c0.a);
}

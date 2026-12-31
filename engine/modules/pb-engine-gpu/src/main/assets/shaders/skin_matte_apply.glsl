#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uBase;
uniform sampler2D uWeight;
uniform float uMatte;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 c = texelFetch(uIn, p, 0).rgb;
    float lum = luma601(c);
    float m = texelFetch(uWeight, p, 0).r * sstep(0.08, 0.34, lum);
    float hl = sstep01((lum - 0.55) / 0.35);
    float k = uMatte * m * hl;
    float base = texelFetch(uBase, p, 0).r;
    float ratio = 1.0 - max(0.0, lum - base) * k * 0.8 / max(lum, 0.001);
    fragColor = vec4(c * ratio, 1.0);
}

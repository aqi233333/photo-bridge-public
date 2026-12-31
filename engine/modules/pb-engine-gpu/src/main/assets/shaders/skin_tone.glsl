#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uWeight;
uniform int uType;
uniform float uAmount;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 c = texelFetch(uIn, p, 0).rgb;
    float m = texelFetch(uWeight, p, 0).r * uAmount;
    if (m <= 0.003) {
        fragColor = vec4(c, 1.0);
        return;
    }
    float lum = luma601(c);
    vec3 t;
    if (uType == 0) {
        t = lum + (c - lum) * 0.72;
        t = t * 1.06 + 0.015;
    } else if (uType == 1) {
        t = vec3(c.r * 1.055 + 0.004, c.g * 0.992, c.b * 0.992);
    } else if (uType == 2) {
        t = vec3(c.r * 0.985, c.g, c.b * 1.045);
    } else {
        t = vec3(c.r * 1.04 + 0.003, c.g, c.b * 0.965);
    }
    float hl = sstep01((lum - 0.72) / 0.22);
    float hairW = sstep(0.08, 0.34, lum);
    m *= (1.0 - 0.85 * hl) * hairW;
    fragColor = vec4(min(vec3(1.0), c + (t - c) * m), 1.0);
}

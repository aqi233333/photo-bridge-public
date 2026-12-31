#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uWeight;
uniform sampler2D uLow;
uniform float uUnify;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 c = texelFetch(uIn, p, 0).rgb;
    float w = texelFetch(uWeight, p, 0).r;
    vec3 low = texelFetch(uLow, p, 0).rgb;
    if (w <= 0.001 || low.r <= 0.001) {
        fragColor = vec4(c, 1.0);
        return;
    }
    float y = luma601(c);
    float u = (c.b - y) / 1.772;
    float v = (c.r - y) / 1.402;
    float k = clamp(uUnify, 0.0, 1.0) * w;
    u += (low.g / low.r - u) * k;
    v += (low.b / low.r - v) * k;
    vec3 o = vec3(
        clamp(y + 1.402 * v, 0.0, 1.0),
        clamp(y - 0.344136 * u - 0.714136 * v, 0.0, 1.0),
        clamp(y + 1.772 * u, 0.0, 1.0));
    fragColor = vec4(o, 1.0);
}

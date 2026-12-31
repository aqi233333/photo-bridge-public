#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uAB;
uniform sampler2D uGuide;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec2 ab = texelFetch(uAB, p, 0).rg;
    float guide = luma601(texelFetch(uGuide, p, 0).rgb);
    fragColor = vec4(ab.x * guide + ab.y, 0.0, 0.0, 1.0);
}

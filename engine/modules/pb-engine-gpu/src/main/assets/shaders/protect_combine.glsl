#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uHard;
uniform sampler2D uSoft;
uniform int uRadius;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uSoft, 0);
    float soft = boxBlur1D(uSoft, p, uRadius, 1, 0, size);
    float hard = texelFetch(uHard, p, 0).r;
    fragColor = vec4(max(hard, soft), 0.0, 0.0, 1.0);
}

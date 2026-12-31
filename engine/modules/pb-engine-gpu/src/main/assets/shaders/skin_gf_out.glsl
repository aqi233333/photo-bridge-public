#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uMeanA;
uniform sampler2D uMeanB;
uniform sampler2D uGuide;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float guide = luma601(texelFetch(uGuide, p, 0).rgb);
    fragColor = vec4(texelFetch(uMeanA, p, 0).rgb * guide + texelFetch(uMeanB, p, 0).rgb, 1.0);
}

#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uT;
uniform int uDir;
uniform int uRadius;
uniform int uClamp;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float v = boxBlur1D(uT, p, uRadius, uDir, 2, textureSize(uT, 0));
    if (uClamp != 0) v = clamp(v, 0.12, 1.0);
    fragColor = vec4(v, 0.0, 0.0, 1.0);
}

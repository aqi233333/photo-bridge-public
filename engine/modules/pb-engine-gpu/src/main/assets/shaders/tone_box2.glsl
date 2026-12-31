#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform int uDir;
uniform int uRadius;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    fragColor = boxBlur1D4(source, p, uRadius, uDir, 2, textureSize(source, 0));
}

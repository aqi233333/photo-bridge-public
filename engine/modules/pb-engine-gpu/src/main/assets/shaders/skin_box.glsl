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
    fragColor = boxBlur1D4(source, ivec2(gl_FragCoord.xy), uRadius, uDir, 0, textureSize(source, 0));
}

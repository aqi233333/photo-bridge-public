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
    float v = boxBlur1D(source, ivec2(gl_FragCoord.xy), uRadius, uDir, 1, textureSize(source, 0));
    fragColor = vec4(v, 0.0, 0.0, 1.0);
}

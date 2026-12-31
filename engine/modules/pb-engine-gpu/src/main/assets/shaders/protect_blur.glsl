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
    ivec2 size = textureSize(source, 0);
    fragColor = vec4(boxBlur1D(source, p, uRadius, uDir, 0, size), 0.0, 0.0, 1.0);
}

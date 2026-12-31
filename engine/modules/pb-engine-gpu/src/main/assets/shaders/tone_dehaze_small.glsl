#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform ivec2 uSmallSize;

out vec4 fragColor;

void main() {
    ivec2 small = clamp(ivec2(gl_FragCoord.xy), ivec2(0), uSmallSize - 1);
    vec4 s = downsampleQuarter(source, small, textureSize(source, 0), uSmallSize);
    fragColor = vec4(s.rgb, 1.0);
}

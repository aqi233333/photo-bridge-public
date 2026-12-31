#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;

out vec4 fragColor;

void main() {
    vec3 c = texelFetch(source, ivec2(gl_FragCoord.xy), 0).rgb;
    fragColor = vec4(luma709(c), 0.0, 0.0, 1.0);
}

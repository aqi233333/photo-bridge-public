#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;

out vec4 fragColor;

void main() {
    vec4 c = texelFetch(source, ivec2(gl_FragCoord.xy), 0);
    fragColor = vec4(luma601(c.rgb), 0.0, 0.0, 1.0);
}

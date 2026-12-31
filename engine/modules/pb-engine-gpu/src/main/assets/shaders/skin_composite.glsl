#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uInput;
uniform sampler2D uRoiOut;
uniform ivec2 uRoi;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 q = p - uRoi;
    vec4 base = texelFetch(uInput, p, 0);
    if (base.a == 0.0) {
        fragColor = base;
        return;
    }
    ivec2 size = textureSize(uRoiOut, 0);
    if (q.x < 0 || q.y < 0 || q.x >= size.x || q.y >= size.y) {
        fragColor = base;
        return;
    }
    vec3 c = clamp(texelFetch(uRoiOut, q, 0).rgb, 0.0, 1.0);
    fragColor = vec4(to8(c) / 255.0, base.a);
}

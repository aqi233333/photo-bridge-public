#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform int uRadius;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    int w = textureSize(source, 0).x;
    float sum0 = 0.0;
    float sum1 = 0.0;
    float count = 0.0;
    for (int t = -uRadius; t <= uRadius; ++t) {
        int i = p.x + t;
        if (i >= 0 && i < w) {
            float l = luma601(texelFetch(source, ivec2(i, p.y), 0).rgb);
            sum0 += l;
            sum1 += l * l;
            count += 1.0;
        }
    }
    fragColor = vec4(sum0 / max(count, 1.0), sum1 / max(count, 1.0), 0.0, 1.0);
}

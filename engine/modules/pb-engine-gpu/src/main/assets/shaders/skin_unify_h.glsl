#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uWeight;
uniform int uRadius;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    int w = textureSize(uIn, 0).x;
    vec3 sum = vec3(0.0);
    float count = 0.0;
    for (int t = -uRadius; t <= uRadius; ++t) {
        int i = p.x + t;
        if (i >= 0 && i < w) {
            ivec2 q = ivec2(i, p.y);
            vec3 c = texelFetch(uIn, q, 0).rgb;
            float y = luma601(c);
            float x = texelFetch(uWeight, q, 0).r *
                sstep(0.08, 0.34, y) * (1.0 - sstep(0.72, 0.94, y));
            sum += vec3(x, (c.b - y) / 1.772 * x, (c.r - y) / 1.402 * x);
            count += 1.0;
        }
    }
    fragColor = vec4(sum / max(count, 1.0), 1.0);
}

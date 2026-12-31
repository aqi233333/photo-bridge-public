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
    vec3 sum = vec3(0.0);
    float count = 0.0;
    for (int t = -uRadius; t <= uRadius; ++t) {
        int i = p.x + t;
        if (i >= 0 && i < w) {
            vec3 c = texelFetch(source, ivec2(i, p.y), 0).rgb;
            sum += luma601(c) * c;
            count += 1.0;
        }
    }
    fragColor = vec4(sum / max(count, 1.0), 1.0);
}

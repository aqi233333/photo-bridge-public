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
    ivec2 full = textureSize(source, 0);
    int x0 = small.x * 4;
    int y0 = small.y * 4;
    int x1 = (small.x == uSmallSize.x - 1) ? full.x - 1 : min(x0 + 3, full.x - 1);
    int y1 = (small.y == uSmallSize.y - 1) ? full.y - 1 : min(y0 + 3, full.y - 1);
    float sum = 0.0;
    for (int y = y0; y <= y1; ++y)
        for (int x = x0; x <= x1; ++x)
            sum += luma709(texelFetch(source, ivec2(x, y), 0).rgb);
    fragColor = vec4(sum / float((x1 - x0 + 1) * (y1 - y0 + 1)), 0.0, 0.0, 1.0);
}

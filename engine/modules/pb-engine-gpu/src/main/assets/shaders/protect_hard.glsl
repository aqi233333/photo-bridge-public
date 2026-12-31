#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform vec4 uPoly[32];
uniform vec4 uRanges[3];
uniform vec4 uBounds[6];

out vec4 fragColor;

bool regionHit(int start, int len, vec4 b, vec2 p) {
    if (p.x < b.x || p.x > b.z || p.y < b.y || p.y > b.w) return false;
    vec2 poly[MAX_POLY];
    for (int i = 0; i < MAX_POLY; ++i) poly[i] = vec2(0.0);
    for (int i = 0; i < len; ++i) {
        int idx = start + i;
        vec4 v = uPoly[idx >> 1];
        poly[i] = ((idx & 1) == 0) ? v.xy : v.zw;
    }
    return insidePolygon(p, poly, len);
}

void main() {
    vec2 p = gl_FragCoord.xy - 0.5;
    float v = 0.0;
    if (regionHit(int(uRanges[0].x), int(uRanges[0].y), uBounds[0], p) ||
        regionHit(int(uRanges[0].z), int(uRanges[0].w), uBounds[1], p) ||
        regionHit(int(uRanges[1].x), int(uRanges[1].y), uBounds[2], p) ||
        regionHit(int(uRanges[1].z), int(uRanges[1].w), uBounds[3], p) ||
        regionHit(int(uRanges[2].x), int(uRanges[2].y), uBounds[4], p) ||
        regionHit(int(uRanges[2].z), int(uRanges[2].w), uBounds[5], p)) {
        v = 1.0;
    }
    fragColor = vec4(v, 0.0, 0.0, 1.0);
}

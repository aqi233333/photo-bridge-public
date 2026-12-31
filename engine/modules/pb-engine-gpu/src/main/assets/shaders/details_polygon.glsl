#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform ivec2 uRoi;
uniform vec4 uPolyV[8];
uniform int uN;
uniform float uAmount;
uniform float uLow;
uniform float uHigh;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    vec4 c = texelFetch(uIn, q, 0);
    if (c.a != 1.0) { fragColor = c; return; }
    vec2 p = vec2(q + uRoi);
    vec2 poly[MAX_POLY];
    for (int i = 0; i < MAX_POLY; ++i) poly[i] = vec2(0.0);
    for (int i = 0; i < uN; ++i) {
        vec4 v = uPolyV[i >> 1];
        poly[i] = ((i & 1) == 0) ? v.xy : v.zw;
    }
    if (!insidePolygon(p, poly, uN)) { fragColor = c; return; }
    float lum = luma601(c.rgb);
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float sat = (maxC - minC) / max(0.01, maxC);
    float k = uAmount * sstep(uLow, uHigh, lum) *
              (1.0 - sstep(0.18, 0.5, sat)) *
              (1.0 - sstep(0.85, 0.99, lum)) * 0.45;
    if (k <= 0.0005) { fragColor = c; return; }
    vec3 target = (vec3(lum) + (c.rgb - vec3(lum)) * 0.7) * 1.05 + 0.01;
    fragColor = vec4(to8(c.rgb + (target - c.rgb) * k) / 255.0, c.a);
}

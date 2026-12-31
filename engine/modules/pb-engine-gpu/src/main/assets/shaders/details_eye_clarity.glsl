#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uLow;
uniform ivec2 uRoi;
uniform vec4 uPolyV[8];
uniform int uN;
uniform float uAmount;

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
    float delta = clamp((luma601(c.rgb) - texelFetch(uLow, q, 0).r) * 0.35 * uAmount, -0.025, 0.025);
    if (abs(delta) < 0.002) { fragColor = c; return; }
    fragColor = vec4(to8(c.rgb + delta) / 255.0, c.a);
}

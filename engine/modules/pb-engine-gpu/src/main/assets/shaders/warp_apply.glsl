#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform sampler2D uAtlas;
uniform int uPeople;
uniform vec4 uRect[8];
uniform vec4 uDims[8];
uniform vec2 uScale;

out vec4 fragColor;

const int ATLAS_ROWS = 160;

vec2 gridNode(int k, ivec2 i) {
    return texelFetch(uAtlas, ivec2(i.x, k * ATLAS_ROWS + i.y), 0).rg;
}

vec2 gridSample(int k, vec2 q) {
    vec4 r = uRect[k];
    if (q.x <= r.x || q.y <= r.y || q.x >= r.x + r.z || q.y >= r.y + r.w) return vec2(0.0);
    vec4 g = uDims[k];
    vec2 gxy = (q - r.xy) / g.zw;
    ivec2 i = clamp(ivec2(gxy), ivec2(0), ivec2(int(g.x) - 2, int(g.y) - 2));
    vec2 t = clamp(gxy - vec2(i), 0.0, 1.0);
    vec2 v00 = gridNode(k, i);
    vec2 v10 = gridNode(k, i + ivec2(1, 0));
    vec2 v01 = gridNode(k, i + ivec2(0, 1));
    vec2 v11 = gridNode(k, i + ivec2(1, 1));
    return (v00 * (1.0 - t.x) + v10 * t.x) * (1.0 - t.y) + (v01 * (1.0 - t.x) + v11 * t.x) * t.y;
}

void main() {
    ivec2 size = textureSize(source, 0);
    vec2 p = gl_FragCoord.xy * uScale;
    vec2 q = p;
    for (int k = uPeople - 1; k >= 0; --k) {
        q = q - gridSample(k, q);
    }
    vec2 px = clamp(q / uScale - 0.5, vec2(0.0), vec2(size) - 1.0);
    ivec2 i0 = ivec2(floor(px));
    ivec2 i1 = min(i0 + 1, size - 1);
    vec2 f = px - vec2(i0);
    vec4 s00 = texelFetch(source, ivec2(i0.x, i0.y), 0);
    vec4 s10 = texelFetch(source, ivec2(i1.x, i0.y), 0);
    vec4 s01 = texelFetch(source, ivec2(i0.x, i1.y), 0);
    vec4 s11 = texelFetch(source, ivec2(i1.x, i1.y), 0);
    float alpha = mix(mix(s00.a, s10.a, f.x), mix(s01.a, s11.a, f.x), f.y);
    vec3 premul =
        mix(
            mix(s00.rgb * s00.a, s10.rgb * s10.a, f.x),
            mix(s01.rgb * s01.a, s11.rgb * s11.a, f.x),
            f.y
        );
    int a = int(floor(alpha * 255.0 + 0.5));
    vec3 rgb = (a == 0) ? vec3(0.0) : premul / max(alpha, 1e-6);
    fragColor = vec4(floor(clamp(rgb, 0.0, 1.0) * 255.0 + 0.5), float(a)) / 255.0;
}

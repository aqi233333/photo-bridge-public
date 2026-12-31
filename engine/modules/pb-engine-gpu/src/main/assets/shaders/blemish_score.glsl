#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uBlur;
uniform sampler2D uMask;
uniform sampler2D uProtect;
uniform ivec2 uRoi;
uniform ivec2 uImageSize;
uniform ivec2 uMaskSize;
uniform float uFaceWidth;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uIn, 0);
    float score = 0.0;
    if (q.x >= 1 && q.x < size.x - 1 && q.y >= 1 && q.y < size.y - 1) {
        vec4 c = texelFetch(uIn, q, 0);
        vec3 l = texelFetch(uIn, q + ivec2(-1, 0), 0).rgb;
        vec3 r = texelFetch(uIn, q + ivec2(1, 0), 0).rgb;
        vec3 u = texelFetch(uIn, q + ivec2(0, -1), 0).rgb;
        vec3 d = texelFetch(uIn, q + ivec2(0, 1), 0).rgb;
        float gx = abs(r.r - l.r) + abs(r.g - l.g) + abs(r.b - l.b);
        float gy = abs(d.r - u.r) + abs(d.g - u.g) + abs(d.b - u.b);
        float edge = (gx + gy) * (uFaceWidth / 400.0);
        int mx = min(uMaskSize.x - 1, ((q.x + uRoi.x) * uMaskSize.x) / uImageSize.x);
        int my = min(uMaskSize.y - 1, ((q.y + uRoi.y) * uMaskSize.y) / uImageSize.y);
        float skin = texelFetch(uMask, ivec2(mx, my), 0).r;
        float protect = texelFetch(uProtect, q, 0).r;
        if (skin > 0.8 && protect <= 0.01 && edge <= 0.12) {
            float lum = luma601(c.rgb);
            if (lum >= 0.08) {
                float low = luma601(texelFetch(uBlur, q, 0).rgb);
                float dark = max(0.0, low - lum);
                float redness = max(0.0, c.r - (c.g + c.b) * 0.5 - 0.015);
                score = dark * 3.0 + redness * 1.2;
            }
        }
    }
    fragColor = vec4(score, 0.0, 0.0, 1.0);
}

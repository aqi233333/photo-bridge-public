#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uLow;
uniform sampler2D uMask;
uniform sampler2D uProtect;
uniform ivec2 uRoi;
uniform ivec2 uImageSize;
uniform ivec2 uMaskSize;
uniform vec4 uEye;
uniform vec2 uRad;
uniform float uAmount;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    vec4 c = texelFetch(uIn, q, 0);
    if (c.a != 1.0) { fragColor = c; return; }
    vec2 p = vec2(q + uRoi);
    float d = 1e9;
    d = min(length((p - uEye.xy) / uRad), length((p - uEye.zw) / uRad));
    if (d >= 1.0) { fragColor = c; return; }
    int mx = min(uMaskSize.x - 1, ((q.x + uRoi.x) * uMaskSize.x) / uImageSize.x);
    int my = min(uMaskSize.y - 1, ((q.y + uRoi.y) * uMaskSize.y) / uImageSize.y);
    float skin = texelFetch(uMask, ivec2(mx, my), 0).r;
    float protect = texelFetch(uProtect, q, 0).r;
    float alpha = (1.0 - sstep(0.2, 1.0, d)) * uAmount * skin * (1.0 - protect);
    if (alpha <= 0.0005) { fragColor = c; return; }
    float lum = luma601(c.rgb);
    float delta = clamp(texelFetch(uLow, q, 0).r - lum, 0.0, 0.06) * alpha * 0.65;
    if (delta <= 0.0) { fragColor = c; return; }
    fragColor = vec4(to8(c.rgb + delta) / 255.0, c.a);
}

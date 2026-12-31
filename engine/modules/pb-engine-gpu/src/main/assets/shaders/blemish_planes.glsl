#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uMask;
uniform sampler2D uProtect;
uniform ivec2 uRoi;
uniform ivec2 uImageSize;
uniform ivec2 uMaskSize;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    float lum = luma601(texelFetch(uIn, q, 0).rgb);
    int mx = min(uMaskSize.x - 1, ((q.x + uRoi.x) * uMaskSize.x) / uImageSize.x);
    int my = min(uMaskSize.y - 1, ((q.y + uRoi.y) * uMaskSize.y) / uImageSize.y);
    float skin = texelFetch(uMask, ivec2(mx, my), 0).r;
    float protect = texelFetch(uProtect, q, 0).r;
    float skinLum = (skin > 0.5 && protect <= 0.01) ? lum : 0.0;
    fragColor = vec4(lum, skinLum, 0.0, 1.0);
}

#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uMask;
uniform sampler2D uProtect;
uniform sampler2D uRoiTex;
uniform ivec2 uRoi;
uniform ivec2 uImageSize;
uniform ivec2 uMaskSize;
uniform float uFace;
uniform float uNeck;
uniform float uChin0;
uniform float uChin1;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float fx = (float(p.x + uRoi.x) + 0.5) * float(uMaskSize.x) / float(uImageSize.x) - 0.5;
    float fy = (float(p.y + uRoi.y) + 0.5) * float(uMaskSize.y) / float(uImageSize.y) - 0.5;
    fx = clamp(fx, 0.0, float(uMaskSize.x - 1));
    fy = clamp(fy, 0.0, float(uMaskSize.y - 1));
    int sx = int(fx);
    int sy = int(fy);
    int sx1 = min(uMaskSize.x - 1, sx + 1);
    int sy1 = min(uMaskSize.y - 1, sy + 1);
    float tx = fx - float(sx);
    float ty = fy - float(sy);
    float w00 = texelFetch(uMask, ivec2(sx, sy), 0).r;
    float w10 = texelFetch(uMask, ivec2(sx1, sy), 0).r;
    float w01 = texelFetch(uMask, ivec2(sx, sy1), 0).r;
    float w11 = texelFetch(uMask, ivec2(sx1, sy1), 0).r;
    float weight = (w00 * (1.0 - tx) + w10 * tx) * (1.0 - ty) + (w01 * (1.0 - tx) + w11 * tx) * ty;
    float alpha = texelFetch(uRoiTex, p, 0).a;
    float neck = sstep(uChin0, uChin1, float(p.y));
    float skin = (alpha > 0.0) ? weight * (uFace * (1.0 - neck) + uNeck * neck) : 0.0;
    skin *= 1.0 - texelFetch(uProtect, p, 0).r;
    fragColor = vec4(skin, 0.0, 0.0, 1.0);
}

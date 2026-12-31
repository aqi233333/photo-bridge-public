#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uIn;
uniform sampler2D uRepaired;
uniform sampler2D uPlanes;
uniform sampler2D uRefS;
uniform sampler2D uBlurRGB;
uniform sampler2D uEdges;
uniform sampler2D uMask;
uniform sampler2D uProtect;
uniform ivec2 uRoi;
uniform ivec2 uImageSize;
uniform ivec2 uMaskSize;
uniform float uTone;
uniform int uCorrected;
uniform int uMix;
uniform float uFace;
uniform float uNeck;
uniform float uChin0;
uniform float uChin1;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    vec4 c = texelFetch(uRepaired, q, 0);
    vec4 tone = c;
    if (uTone > 0.0) {
        float lum = texelFetch(uPlanes, q, 0).r;
        float refS = texelFetch(uRefS, q, 0).r;
        int mx = min(uMaskSize.x - 1, ((q.x + uRoi.x) * uMaskSize.x) / uImageSize.x);
        int my = min(uMaskSize.y - 1, ((q.y + uRoi.y) * uMaskSize.y) / uImageSize.y);
        float skin = texelFetch(uMask, ivec2(mx, my), 0).r;
        float protect = texelFetch(uProtect, q, 0).r;
        bool gate = skin > 0.8 && protect <= 0.01 && lum >= 0.08 && refS > 0.0;
        if (gate && uCorrected == 1) {
            gate = c.a == 1.0 && texelFetch(uEdges, q, 0).r <= 0.12;
        }
        if (gate) {
            float d = refS - lum;
            if (d > 0.015) {
                float wgt = min(1.0, d / 0.05) * 0.9;
                if (wgt > 0.01) {
                    float y = lum;
                    float cb = (c.b - y) / 1.772;
                    float cr = (c.r - y) / 1.402;
                    float yt = min(refS, y + 0.10);
                    float y2 = y + (yt - y) * wgt;
                    vec3 brgb = texelFetch(uBlurRGB, q, 0).rgb;
                    float yb = luma601(brgb);
                    float cbT = (brgb.b - yb) / 1.772;
                    float crT = (brgb.r - yb) / 1.402;
                    float k = min(1.0, wgt * 0.85);
                    float cb2 = cb + (cbT - cb) * k;
                    float cr2 = cr + (crT - cr) * k;
                    vec3 n = vec3(
                        y2 + 1.402 * cr2,
                        y2 - 0.344136 * cb2 - 0.714136 * cr2,
                        y2 + 1.772 * cb2);
                    tone = vec4(to8(c.rgb + (n - c.rgb) * uTone) / 255.0, 1.0);
                }
            }
        }
    }
    if (uMix == 1) {
        vec4 in0 = texelFetch(uIn, q, 0);
        float y = float(q.y + uRoi.y);
        float neck = sstep(uChin0, uChin1, y);
        float amount = uFace * (1.0 - neck) + uNeck * neck;
        vec3 old8 = to8(in0.rgb);
        vec3 new8 = to8(tone.rgb);
        fragColor = vec4(floor(clamp(old8 + (new8 - old8) * amount, 0.0, 255.0) + 0.5) / 255.0, in0.a);
    } else {
        fragColor = tone;
    }
}

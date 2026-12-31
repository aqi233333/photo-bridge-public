#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D uCh;
uniform sampler2D uFine;
uniform sampler2D uBase;
uniform sampler2D uWeight;
uniform float uSmooth;
uniform float uTexture;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 ch = texelFetch(uCh, p, 0).rgb;
    float m = texelFetch(uWeight, p, 0).r;
    float lum = luma601(ch);
    float hl = sstep01((lum - 0.78) / 0.17);
    float amount = uSmooth * m * (1.0 - 0.8 * hl);
    float fineKeep = 1.0 - amount * (1.0 - uTexture);
    float mediumKeep = 1.0 - amount * (1.0 - 0.35 * uTexture);
    vec3 fine = texelFetch(uFine, p, 0).rgb;
    vec3 base = texelFetch(uBase, p, 0).rgb;
    fragColor = vec4(base + (fine - base) * mediumKeep + (ch - fine) * fineKeep, 1.0);
}

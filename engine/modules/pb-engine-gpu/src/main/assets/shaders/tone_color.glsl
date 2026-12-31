#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform sampler2D uGain;
uniform sampler2D uLift;
uniform sampler2D uHsl;
uniform int uHasLocal;
uniform int uHasLift;
uniform int uMonochrome;
uniform float uSaturation;
uniform float uVibrance;
uniform int uHslActive;
uniform float uVignette;

out vec4 fragColor;

float srgbToLinear(float c) {
    return (c <= 0.04045) ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4);
}

float linearToSrgb(float c) {
    return (c <= 0.0031308) ? c * 12.92 : 1.055 * pow(c, 1.0 / 2.4) - 0.055;
}

void rgb2hsl(vec3 c, out float h, out float s, out float l) {
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    l = 0.5 * (mx + mn);
    float d = mx - mn;
    if (d < 1e-6) {
        h = 0.0;
        s = 0.0;
        return;
    }
    s = (l > 0.5) ? d / max(2.0 - mx - mn, 1e-6) : d / max(mx + mn, 1e-6);
    if (mx == c.r) {
        h = 60.0 * ((c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0));
    } else if (mx == c.g) {
        h = 60.0 * ((c.b - c.r) / d + 2.0);
    } else {
        h = 60.0 * ((c.r - c.g) / d + 4.0);
    }
    if (h < 0.0) h += 360.0;
    if (h >= 360.0) h -= 360.0;
}

float hue2rgb(float p, float q, float t) {
    if (t < 0.0) t += 1.0;
    if (t > 1.0) t -= 1.0;
    if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
    if (t < 1.0 / 2.0) return q;
    if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
    return p;
}

vec3 hsl2rgb(float h, float s, float l) {
    if (s < 1e-6) return vec3(l);
    float q = (l < 0.5) ? l * (1.0 + s) : l + s - l * s;
    float p = 2.0 * l - q;
    float hn = h / 360.0;
    return vec3(hue2rgb(p, q, hn + 1.0 / 3.0), hue2rgb(p, q, hn), hue2rgb(p, q, hn - 1.0 / 3.0));
}

vec3 applyHsl(vec3 c) {
    float h, s, l;
    rgb2hsl(c, h, s, l);
    if (s < 1e-5) return c;
    int i = int(h);
    i = min(i, 359);
    float f = h - float(i);
    vec3 t0 = texelFetch(uHsl, ivec2(i, 0), 0).rgb;
    vec3 t1 = texelFetch(uHsl, ivec2(i + 1, 0), 0).rgb;
    float d = mix(t0.x, t1.x, f);
    float kS = mix(t0.y, t1.y, f);
    float kL = mix(t0.z, t1.z, f);
    float h2 = h + d;
    if (h2 < 0.0) h2 += 360.0;
    if (h2 >= 360.0) h2 -= 360.0;
    float s2 = clamp(s * kS, 0.0, 1.0);
    float l2 = (kL == 1.0) ? l : pow(clamp(l, 0.0, 1.0), 1.0 / kL);
    return hsl2rgb(h2, s2, l2);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(source, 0);
    vec4 s = texelFetch(source, p, 0);
    vec3 c = s.rgb;

    if (uHasLocal != 0 || uHasLift != 0) {
        float g = 1.0;
        vec2 coord = vec2(p) + 0.5;
        if (uHasLocal != 0) g *= sampleSmall(uGain, coord, 4.0, vec2(textureSize(uGain, 0)));
        if (uHasLift != 0) g *= sampleSmall(uLift, coord, 4.0, vec2(textureSize(uLift, 0)));
        float y = luma709(c);
        float y2 = y * g;
        float k = sqrt(g * sqrt(g));
        c = clamp(vec3(y2) + (c - y) * k, 0.0, 1.0);
    }

    if (uMonochrome != 0) {
        float y = 0.2126 * srgbToLinear(c.r) + 0.7152 * srgbToLinear(c.g) + 0.0722 * srgbToLinear(c.b);
        c = vec3(linearToSrgb(clamp(y, 0.0, 1.0)));
    } else {
        if (uSaturation != 1.0) {
            float y = luma709(c);
            c = clamp(y + (c - y) * uSaturation, 0.0, 1.0);
        }
        if (uVibrance != 0.0) {
            float y = luma709(c);
            float mx = max(c.r, max(c.g, c.b));
            float mn = min(c.r, min(c.g, c.b));
            float w = 1.0 + (uVibrance / 100.0) * (1.0 - (mx - mn));
            c = clamp(y + (c - y) * w, 0.0, 1.0);
        }
    }
    if (uHslActive != 0) c = applyHsl(c);
    if (uVignette != 0.0) {
        float nx = 2.0 * (float(p.x) + 0.5) / max(float(size.x), 1.0) - 1.0;
        float ny = 2.0 * (float(p.y) + 0.5) / max(float(size.y), 1.0) - 1.0;
        float radius = sqrt((nx * nx + ny * ny) * 0.5);
        float t = clamp((radius - 0.45) / 0.55, 0.0, 1.0);
        float vg = 1.0 + clamp(uVignette / 100.0, -1.0, 1.0) * (t * t * (3.0 - 2.0 * t)) * 0.6;
        c = clamp(c * vg, 0.0, 1.0);
    }
    fragColor = vec4(to8(c) / 255.0, s.a);
}

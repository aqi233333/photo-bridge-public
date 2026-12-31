#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uAB;
uniform sampler2D uY;
uniform float uShadows;
uniform float uHighlights;
uniform float uClarity;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec2 ab = texelFetch(uAB, p, 0).rg;
    float y = texelFetch(uY, p, 0).r;
    float base = ab.x * y + ab.y;
    float b2 = clamp(base + uShadows * 0.55 * (1.0 - base) * (1.0 - base) +
                     uHighlights * 0.55 * base * base, 0.0, 1.0);
    float detail = y - base;
    float y2 = b2 + detail * (1.0 + uClarity / 100.0 * 1.5);
    fragColor = vec4(clamp(y2 / max(y, 1e-3), 0.05, 4.0), 0.0, 0.0, 1.0);
}

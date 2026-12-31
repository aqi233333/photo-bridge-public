#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uIn;
uniform sampler2D uBlur;
uniform sampler2D uWeight;
uniform float uClarity;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 c = texelFetch(uIn, p, 0).rgb;
    float m = texelFetch(uWeight, p, 0).r * uClarity * 0.65;
    if (abs(m) <= 0.003) {
        fragColor = vec4(c, 1.0);
        return;
    }
    vec3 blur = texelFetch(uBlur, p, 0).rgb;
    fragColor = vec4(clamp(c + (c - blur) * m, 0.0, 1.0), 1.0);
}

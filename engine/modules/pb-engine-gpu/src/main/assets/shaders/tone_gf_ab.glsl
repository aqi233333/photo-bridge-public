#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uMeans;
uniform float uEps;

out vec4 fragColor;

void main() {
    vec2 m = texelFetch(uMeans, ivec2(gl_FragCoord.xy), 0).rg;
    float var = max(m.y - m.x * m.x, 0.0);
    float a = var / (var + uEps);
    float b = (1.0 - a) * m.x;
    fragColor = vec4(a, b, 0.0, 1.0);
}

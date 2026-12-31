#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uStats;
uniform float uEps;

out vec4 fragColor;

void main() {
    vec2 st = texelFetch(uStats, ivec2(gl_FragCoord.xy), 0).rg;
    float var = max(0.0, st.y - st.x * st.x);
    float a = var / (var + uEps);
    fragColor = vec4(a, (1.0 - a) * st.x, 0.0, 1.0);
}

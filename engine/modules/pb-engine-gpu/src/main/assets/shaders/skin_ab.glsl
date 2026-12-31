#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uMeanP;
uniform sampler2D uCov;
uniform sampler2D uStats;
uniform float uEps;
uniform int uPart;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec3 meanP = texelFetch(uMeanP, p, 0).rgb;
    vec3 cov = texelFetch(uCov, p, 0).rgb;
    vec2 st = texelFetch(uStats, p, 0).rg;
    float mean = st.x;
    float var = max(0.0, st.y - mean * mean);
    vec3 a = (cov - mean * meanP) / (var + uEps);
    vec3 v = (uPart == 0) ? a : (meanP - a * mean);
    fragColor = vec4(v, 1.0);
}

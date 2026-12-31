#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uAB;
uniform sampler2D uY;
uniform float uAmount;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec2 ab = texelFetch(uAB, p, 0).rg;
    float y = texelFetch(uY, p, 0).r;
    float l = clamp(ab.x * y + ab.y, 1e-3, 1.0);
    float lift = 1.0 + uAmount * 3.0 * pow(1.0 - l, 1.6);
    fragColor = vec4(clamp(lift, 1.0, 4.0), 0.0, 0.0, 1.0);
}

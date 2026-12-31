#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform sampler2D uY;
uniform sampler2D uB;
uniform float uAmount;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 s = texelFetch(source, p, 0);
    float y = texelFetch(uY, p, 0).r;
    float b = texelFetch(uB, p, 0).r;
    float d = y - b;
    if (abs(d) < 0.004) {
        fragColor = vec4(to8(s.rgb) / 255.0, s.a);
        return;
    }
    d -= (d > 0.0) ? 0.004 : -0.004;
    float f = (y + uAmount * d) / max(y, 1e-4);
    fragColor = vec4(to8(s.rgb * f) / 255.0, s.a);
}

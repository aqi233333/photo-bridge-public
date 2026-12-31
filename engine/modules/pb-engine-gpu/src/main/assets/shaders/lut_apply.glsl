#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler3D;

#include "common.glsl"

uniform sampler2D source;
uniform sampler3D uLut;
uniform float uAmount;
uniform int uSize;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 s = texelFetch(source, p, 0);
    vec3 c = s.rgb;
    float n = float(uSize);
    vec3 uvw = clamp(c, 0.0, 1.0) * ((n - 1.0) / n) + 0.5 / n;
    vec3 mapped = texture(uLut, uvw).rgb;
    vec3 o = c + (mapped - c) * uAmount;
    fragColor = vec4(to8(o) / 255.0, s.a);
}

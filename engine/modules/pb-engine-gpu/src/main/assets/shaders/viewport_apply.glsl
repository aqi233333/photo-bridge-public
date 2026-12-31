#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

#include "common.glsl"

uniform sampler2D source;
uniform vec4 uInvA;
uniform vec2 uInvT;
uniform vec2 uSrcSize;

out vec4 fragColor;

void main() {
    vec2 o = gl_FragCoord.xy;
    vec2 s = vec2(uInvA.x * o.x + uInvA.y * o.y + uInvT.x, uInvA.z * o.x + uInvA.w * o.y + uInvT.y);
    vec4 c = texture(source, s / uSrcSize);
    fragColor = vec4(to8(c.rgb) / 255.0, c.a);
}

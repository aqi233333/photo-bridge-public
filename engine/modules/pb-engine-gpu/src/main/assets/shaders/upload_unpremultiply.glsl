#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D source;

out vec4 fragColor;

void main() {
    vec4 c = texelFetch(source, ivec2(gl_FragCoord.xy), 0);
    fragColor = c.a > 0.0 ? vec4(c.rgb / c.a, c.a) : vec4(0.0, 0.0, 0.0, c.a);
}

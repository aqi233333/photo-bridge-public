#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uY;

out vec4 fragColor;

void main() {
    float i = texelFetch(uY, ivec2(gl_FragCoord.xy), 0).r;
    fragColor = vec4(i, i * i, 0.0, 1.0);
}

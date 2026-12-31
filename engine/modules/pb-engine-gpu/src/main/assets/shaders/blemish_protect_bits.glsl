#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D source;

out vec4 fragColor;

void main() {
    float protect = texelFetch(source, ivec2(gl_FragCoord.xy), 0).r;
    fragColor = vec4(protect <= 0.01 ? 1.0 : 0.0, 0.0, 0.0, 1.0);
}

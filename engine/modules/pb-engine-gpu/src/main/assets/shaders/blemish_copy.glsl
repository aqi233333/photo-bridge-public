#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D source;
uniform ivec2 uRoi;

out vec4 fragColor;

void main() {
    fragColor = texelFetch(source, ivec2(gl_FragCoord.xy) + uRoi, 0);
}

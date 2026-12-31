#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uSmall;
uniform vec3 uA;
uniform float uOmega;

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uSmall, 0);
    float m = 1e9;
    for (int dy = -1; dy <= 1; ++dy) {
        for (int dx = -1; dx <= 1; ++dx) {
            vec3 c = texelFetch(uSmall, clamp(p + ivec2(dx, dy), ivec2(0), size - 1), 0).rgb;
            m = min(m, min(c.r / uA.r, min(c.g / uA.g, c.b / uA.b)));
        }
    }
    fragColor = vec4(1.0 - uOmega * m, 0.0, 0.0, 1.0);
}

#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D source;
uniform int uDir;
uniform int uRadius;
uniform float uKernel[19];

out vec4 fragColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(source, 0);
    int limit = (uDir == 0) ? size.x : size.y;
    float acc = 0.0;
    for (int t = -uRadius; t <= uRadius; ++t) {
        int i = (uDir == 0 ? p.x : p.y) + t;
        int j = clamp(i, 0, limit - 1);
        ivec2 q = (uDir == 0) ? ivec2(j, p.y) : ivec2(p.x, j);
        acc += texelFetch(source, q, 0).r * uKernel[t + uRadius];
    }
    fragColor = vec4(acc, 0.0, 0.0, 1.0);
}

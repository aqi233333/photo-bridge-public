#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uIn;
uniform float uFaceWidth;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uIn, 0);
    float edge = 0.0;
    if (q.x >= 1 && q.x < size.x - 1 && q.y >= 1 && q.y < size.y - 1) {
        vec3 a = texelFetch(uIn, q + ivec2(-1, 0), 0).rgb;
        vec3 b = texelFetch(uIn, q + ivec2(1, 0), 0).rgb;
        vec3 c = texelFetch(uIn, q + ivec2(0, -1), 0).rgb;
        vec3 d = texelFetch(uIn, q + ivec2(0, 1), 0).rgb;
        float l1 = abs(a.r - b.r) + abs(a.g - b.g) + abs(a.b - b.b) +
                   abs(c.r - d.r) + abs(c.g - d.g) + abs(c.b - d.b);
        edge = l1 * (uFaceWidth / 400.0);
    }
    fragColor = vec4(edge, 0.0, 0.0, 1.0);
}

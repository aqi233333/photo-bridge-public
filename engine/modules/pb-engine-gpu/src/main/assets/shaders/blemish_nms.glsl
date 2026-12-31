#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uScore;
uniform int uRadius;
uniform ivec2 uBand0;
uniform ivec2 uBand1;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uScore, 0);
    float s = texelFetch(uScore, q, 0).r;
    float peak = s;
    if (s > 0.0 && q.x >= uBand0.x && q.x < uBand1.x && q.y >= uBand0.y && q.y < uBand1.y) {
        bool isPeak = true;
        for (int dy = -uRadius; dy <= uRadius && isPeak; ++dy) {
            for (int dx = -uRadius; dx <= uRadius; ++dx) {
                if (dx == 0 && dy == 0) continue;
                ivec2 n = q + ivec2(dx, dy);
                if (n.x < 0 || n.y < 0 || n.x >= size.x || n.y >= size.y) continue;
                if (texelFetch(uScore, n, 0).r > s) {
                    isPeak = false;
                    break;
                }
            }
        }
        if (!isPeak) peak = 0.0;
    }
    fragColor = vec4(peak, 0.0, 0.0, 1.0);
}

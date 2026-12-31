#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D source;
uniform int uDir;
uniform int uRadius;
uniform int uChannel;
uniform int uCorrected;

out vec4 fragColor;

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(source, 0);
    bool row = uDir == 0;
    int pos = row ? q.x : q.y;
    int len = row ? size.x : size.y;
    int lo = max(0, pos - uRadius);
    int hi = uCorrected == 1 ? min(len - 1, pos + uRadius) : pos;
    float best = 0.0;
    for (int i = lo; i <= hi; ++i) {
        ivec2 p = row ? ivec2(i, q.y) : ivec2(q.x, i);
        vec2 v = texelFetch(source, p, 0).rg;
        best = max(best, uChannel == 0 ? v.r : v.g);
    }
    fragColor = vec4(best, 0.0, 0.0, 1.0);
}

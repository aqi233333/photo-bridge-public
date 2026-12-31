
#ifndef PB_COMMON_GLSL
#define PB_COMMON_GLSL

#ifndef MAX_POLY
#define MAX_POLY 64
#endif

float luma709(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float luma601(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

float sstep(float a, float b, float x) {
    float t = clamp((x - a) / (b - a), 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

float sstep01(float t) {
    t = clamp(t, 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

float scaledRadius(float faceWidth, float base) {
    return max(1.0, floor(faceWidth * base / 400.0 + 0.5));
}

vec3 to8(vec3 c) { return floor(clamp(c, 0.0, 1.0) * 255.0 + 0.5); }

bool insidePolygon(vec2 p, vec2 poly[MAX_POLY], int n) {
    bool inside = false;
    for (int i = 0, j = n - 1; i < n; j = i++) {
        if ((poly[i].y > p.y) != (poly[j].y > p.y) &&
            p.x < (poly[j].x - poly[i].x) * (p.y - poly[i].y) / (poly[j].y - poly[i].y + 1e-9) + poly[i].x)
            inside = !inside;
    }
    return inside;
}

float boxBlur1D(sampler2D src, ivec2 p, int r, int dir, int mode, ivec2 size) {
    if (r <= 0) return texelFetch(src, p, 0).r;
    int axis = (dir == 0) ? size.x : size.y;
    float sum = 0.0;
    float count = 0.0;
    for (int t = -r; t <= r; ++t) {
        int i = ((dir == 0) ? p.x : p.y) + t;
        bool inside = (i >= 0 && i < axis);
        if (mode == 1) {
            if (inside) sum += texelFetch(src, dir == 0 ? ivec2(i, p.y) : ivec2(p.x, i), 0).r;
        } else if (mode == 2) {
            int j = clamp(i, 0, axis - 1);
            sum += texelFetch(src, dir == 0 ? ivec2(j, p.y) : ivec2(p.x, j), 0).r;
            count += 1.0;
        } else {
            if (inside) {
                sum += texelFetch(src, dir == 0 ? ivec2(i, p.y) : ivec2(p.x, i), 0).r;
                count += 1.0;
            }
        }
    }
    return (mode == 1) ? sum / float(2 * r + 1) : sum / max(count, 1.0);
}

vec4 boxBlur1D4(sampler2D src, ivec2 p, int r, int dir, int mode, ivec2 size) {
    if (r <= 0) return texelFetch(src, p, 0);
    int axis = (dir == 0) ? size.x : size.y;
    vec4 sum = vec4(0.0);
    float count = 0.0;
    for (int t = -r; t <= r; ++t) {
        int i = ((dir == 0) ? p.x : p.y) + t;
        bool inside = (i >= 0 && i < axis);
        if (mode == 1) {
            if (inside) sum += texelFetch(src, dir == 0 ? ivec2(i, p.y) : ivec2(p.x, i), 0);
        } else if (mode == 2) {
            int j = clamp(i, 0, axis - 1);
            sum += texelFetch(src, dir == 0 ? ivec2(j, p.y) : ivec2(p.x, j), 0);
            count += 1.0;
        } else {
            if (inside) {
                sum += texelFetch(src, dir == 0 ? ivec2(i, p.y) : ivec2(p.x, i), 0);
                count += 1.0;
            }
        }
    }
    return (mode == 1) ? sum / float(2 * r + 1) : sum / max(count, 1.0);
}

float slidingMax1D(sampler2D src, ivec2 p, int r, int dir, bool centered, ivec2 size) {
    if (r <= 0) return texelFetch(src, p, 0).r;
    int axis = (dir == 0) ? size.x : size.y;
    int base = (dir == 0) ? p.x : p.y;
    int lo = max(0, base - r);
    int hi = centered ? min(axis - 1, base + r) : min(axis - 1, base);
    float result = -3.402823e38;
    for (int i = lo; i <= hi; ++i) {
        float v = texelFetch(src, dir == 0 ? ivec2(i, p.y) : ivec2(p.x, i), 0).r;
        result = max(result, v);
    }
    return result;
}

float sampleSmall(sampler2D small, vec2 fragCoord, float downscale, vec2 smallSize) {
    vec2 f = fragCoord / downscale - 0.5;
    f = clamp(f, vec2(0.0), smallSize - 1.0);
    ivec2 i0 = ivec2(f);
    ivec2 i1 = min(i0 + 1, ivec2(smallSize) - 1);
    vec2 t = f - vec2(i0);
    float v00 = texelFetch(small, ivec2(i0.x, i0.y), 0).r;
    float v10 = texelFetch(small, ivec2(i1.x, i0.y), 0).r;
    float v01 = texelFetch(small, ivec2(i0.x, i1.y), 0).r;
    float v11 = texelFetch(small, ivec2(i1.x, i1.y), 0).r;
    return (v00 * (1.0 - t.x) + v10 * t.x) * (1.0 - t.y) + (v01 * (1.0 - t.x) + v11 * t.x) * t.y;
}

vec4 downsampleQuarter(sampler2D src, ivec2 fragCoord, ivec2 fullSize, ivec2 smallSize) {
    ivec2 c = clamp(fragCoord, ivec2(0), smallSize - 1);
    int x0 = c.x * 4;
    int y0 = c.y * 4;
    int x1 = (c.x == smallSize.x - 1) ? fullSize.x - 1 : min(x0 + 3, fullSize.x - 1);
    int y1 = (c.y == smallSize.y - 1) ? fullSize.y - 1 : min(y0 + 3, fullSize.y - 1);
    vec4 sum = vec4(0.0);
    for (int y = y0; y <= y1; ++y)
        for (int x = x0; x <= x1; ++x)
            sum += texelFetch(src, ivec2(x, y), 0);
    return sum / float((x1 - x0 + 1) * (y1 - y0 + 1));
}


#endif

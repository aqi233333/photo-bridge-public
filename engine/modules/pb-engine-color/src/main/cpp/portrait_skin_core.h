#pragma once
#include <algorithm>
#include <cmath>
#include <functional>
#include <stdexcept>
#include <vector>
namespace photobridge_skin {
struct Image {
    int w = 0, h = 0;
    std::vector<float> px;
};
struct Landmarks {
    std::vector<float> x, y;
    int size() const { return (int)x.size(); }
};
struct Cancelled {};
inline thread_local std::function<void()> checkCurrent;
inline void checkpoint() {
    if (checkCurrent)
        checkCurrent();
}
namespace FM {
constexpr int FACE_OVAL[] = {10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109};
}
void boxBlur(const std::vector<float> &, std::vector<float> &, int, int, int);
static inline float smoothstepf(float e0, float e1, float x) {
    float t = std::clamp((x - e0) / (e1 - e0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

static const float PI = 3.14159265f;

static float faceWidthOf(const Landmarks &lm) {
    if (lm.size() < 468)
        return 400.f;
    float lo = 1e9f, hi = -1e9f;
    for (int i : FM::FACE_OVAL) {
        lo = std::min(lo, lm.x[i]);
        hi = std::max(hi, lm.x[i]);
    }
    return std::max(8.f, hi - lo);
}
static int scaledRadius(float faceWidth, float reference) {
    return std::max(1, (int)std::lround(faceWidth * reference / 400.f));
}
static std::vector<float> featureProtection(const Landmarks &lm, int w, int h);

void boxBlur(const std::vector<float> &src, std::vector<float> &dst,
             int w, int h, int radius) {
    dst.assign(src.size(), 0.0f);
    if (radius <= 0) {
        dst = src;
        return;
    }
    std::vector<float> tmp(src.size());
    for (int y = 0; y < h; ++y) {
        if ((y & 15) == 0)
            checkpoint();
        const float *row = &src[(size_t)y * w];
        float *out = &tmp[(size_t)y * w];
        double sum = 0;
        int cnt = 0;
        for (int i = 0; i <= radius && i < w; ++i) {
            sum += row[i];
            ++cnt;
        }
        for (int x = 0; x < w; ++x) {
            out[x] = (float)(sum / cnt);
            int add = x + radius + 1, sub = x - radius;
            if (add < w) {
                sum += row[add];
                ++cnt;
            }
            if (sub >= 0) {
                sum -= row[sub];
                --cnt;
            }
        }
    }
    for (int x = 0; x < w; ++x) {
        double sum = 0;
        int cnt = 0;
        for (int i = 0; i <= radius && i < h; ++i) {
            sum += tmp[(size_t)i * w + x];
            ++cnt;
        }
        for (int y = 0; y < h; ++y) {
            if ((y & 15) == 0)
                checkpoint();
            dst[(size_t)y * w + x] = (float)(sum / cnt);
            int add = y + radius + 1, sub = y - radius;
            if (add < h) {
                sum += tmp[(size_t)add * w + x];
                ++cnt;
            }
            if (sub >= 0) {
                sum -= tmp[(size_t)sub * w + x];
                --cnt;
            }
        }
    }
}

void boxBlur3(const Image &src, Image &dst, int radius) {
    dst = src;
    if (radius <= 0)
        return;
    int w = src.w, h = src.h;
    for (int c = 0; c < 3; ++c) {
        std::vector<float> plane((size_t)w * h), tmp2;
        for (size_t i = 0; i < plane.size(); ++i)
            plane[i] = src.px[i * 3 + c];
        boxBlur(plane, tmp2, w, h, radius);
        for (size_t i = 0; i < plane.size(); ++i)
            dst.px[i * 3 + c] = tmp2[i];
    }
}

static float lumOf(const Image &im, size_t i) {
    return 0.299f * im.px[i * 3] + 0.587f * im.px[i * 3 + 1] + 0.114f * im.px[i * 3 + 2];
}

static bool pointInPoly(float px, float py,
                        const std::vector<float> &xs, const std::vector<float> &ys) {
    bool inside = false;
    int n = (int)xs.size();
    for (int i = 0, j = n - 1; i < n; j = i++) {
        if ((ys[i] > py) != (ys[j] > py) &&
            px < (xs[j] - xs[i]) * (py - ys[i]) / (ys[j] - ys[i] + 1e-9f) + xs[i])
            inside = !inside;
    }
    return inside;
}

static std::vector<float> featureProtection(const Landmarks &lm, int w, int h) {
    std::vector<float> result((size_t)w * h, 0.f);
    if (lm.size() < 468)
        return result;
    const std::vector<std::vector<int>> regions = {
            {33, 160, 158, 133, 153, 144}, {362, 385, 387, 263, 373, 380}, {70, 63, 105, 66, 107, 55, 65, 52, 53, 46}, {336, 296, 334, 293, 300, 276, 283, 282, 295, 285}, {61, 40, 37, 0, 267, 270, 291, 321, 314, 17, 84, 91}};
    for (const auto &region : regions) {
        std::vector<float> xs, ys;
        float cx = 0, cy = 0;
        for (int i : region) {
            cx += lm.x[i];
            cy += lm.y[i];
        }
        cx /= region.size();
        cy /= region.size();
        for (int i : region) {
            xs.push_back(cx + (lm.x[i] - cx) * 1.12f);
            ys.push_back(cy + (lm.y[i] - cy) * 1.25f);
        }
        const int x0 = std::max(0, (int)*std::min_element(xs.begin(), xs.end()));
        const int x1 = std::min(w - 1, (int)std::ceil(*std::max_element(xs.begin(), xs.end())));
        const int y0 = std::max(0, (int)*std::min_element(ys.begin(), ys.end()));
        const int y1 = std::min(h - 1, (int)std::ceil(*std::max_element(ys.begin(), ys.end())));
        for (int y = y0; y <= y1; ++y)
            for (int x = x0; x <= x1; ++x)
                if (pointInPoly((float)x, (float)y, xs, ys))
                    result[(size_t)y * w + x] = 1.f;
    }
    std::vector<float> soft;
    boxBlur(result, soft, w, h, scaledRadius(faceWidthOf(lm), 2));
    for (size_t i = 0; i < result.size(); ++i)
        result[i] = std::max(result[i], soft[i]);
    return result;
}

std::vector<float> skinMask(const Image &im,
                            const std::vector<float> &polyX,
                            const std::vector<float> &polyY) {
    int w = im.w, h = im.h;
    std::vector<float> mask((size_t)w * h);
    for (int y = 0; y < h; ++y) {
        if ((y & 15) == 0)
            checkpoint();
        for (int x = 0; x < w; ++x) {
            size_t i = (size_t)y * w + x;
            float r = im.px[i * 3], g = im.px[i * 3 + 1], b = im.px[i * 3 + 2];
            float mx = std::max(r, std::max(g, b));
            float mn = std::min(r, std::min(g, b));
            float Y = 16 + 65.481f * r + 128.553f * g + 24.966f * b;
            float Cb = 128 - 37.797f * r - 74.203f * g + 112.0f * b;
            float Cr = 128 + 112.0f * r - 93.786f * g - 18.214f * b;
            float s1 = (Cb >= 77 && Cb <= 127 && Cr >= 133 && Cr <= 180 &&
                        Y > 40 && Y < 250)
                               ? 1.0f
                               : 0.0f;
            float s2 = (r > 95.f / 255 && g > 40.f / 255 && b > 20.f / 255 && mx - mn > 15.f / 255 &&
                        fabsf(r - g) > 15.f / 255 && r > g && r > b)
                               ? 1.0f
                               : 0.0f;
            mask[i] = std::max(s1, s2);
        }
    }
    float polygonWidth = 400.f;
    if (polyX.size() >= 3)
        polygonWidth = *std::max_element(polyX.begin(), polyX.end()) - *std::min_element(polyX.begin(), polyX.end());
    const int colorRadius = scaledRadius(polygonWidth, 4);
    std::vector<float> color;
    boxBlur(mask, color, w, h, colorRadius);
    if ((int)polyX.size() >= 3) {
        std::vector<float> poly((size_t)w * h, 0.0f);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x)
                if (pointInPoly((float)x, (float)y, polyX, polyY))
                    poly[(size_t)y * w + x] = 1.0f;
        float mnx = 1e9f, mxx = -1e9f;
        for (float x : polyX) {
            mnx = std::min(mnx, x);
            mxx = std::max(mxx, x);
        }
        int pr = std::max(3, (int)((mxx - mnx) * 0.04f));
        std::vector<float> polySoft;
        boxBlur(poly, polySoft, w, h, pr);
        for (size_t i = 0; i < color.size(); ++i)
            color[i] *= polySoft[i];
    }
    std::vector<float> b2;
    boxBlur(color, b2, w, h, colorRadius);
    return b2;
}

struct GuidedGuide {
    const std::vector<float> &guide;
    int w, h, r;
    float eps;
    std::vector<float> mean, variance;
    GuidedGuide(const std::vector<float> &input, int width, int height, int radius, float epsilon)
        : guide(input), w(width), h(height), r(radius), eps(epsilon) {
        boxBlur(guide, mean, w, h, r);
        std::vector<float> square(guide.size());
        for (size_t i = 0; i < square.size(); ++i)
            square[i] = guide[i] * guide[i];
        boxBlur(square, variance, w, h, r);
        for (size_t i = 0; i < variance.size(); ++i)
            variance[i] = std::max(0.f, variance[i] - mean[i] * mean[i]);
    }
    std::vector<float> filter(const std::vector<float> &input) const {
        std::vector<float> meanP, product(input.size()), cov, a(input.size()), b(input.size()), meanA, meanB;
        boxBlur(input, meanP, w, h, r);
        for (size_t i = 0; i < input.size(); ++i)
            product[i] = guide[i] * input[i];
        boxBlur(product, cov, w, h, r);
        for (size_t i = 0; i < input.size(); ++i) {
            a[i] = (cov[i] - mean[i] * meanP[i]) / (variance[i] + eps);
            b[i] = meanP[i] - a[i] * mean[i];
        }
        boxBlur(a, meanA, w, h, r);
        boxBlur(b, meanB, w, h, r);
        for (size_t i = 0; i < input.size(); ++i)
            meanA[i] = meanA[i] * guide[i] + meanB[i];
        return meanA;
    }
};

std::vector<float> guidedFilter(const std::vector<float> &I, const std::vector<float> &p, int w, int h, int r, float eps) {
    return GuidedGuide(I, w, h, r, eps).filter(p);
}

static Image smoothSkinImpl(const Image &in, const std::vector<float> &mask,
                            float strength, float texture, int radius) {
    int w = in.w, h = in.h;
    Image out = in;
    size_t n = (size_t)w * h;
    std::vector<float> luma(n), blurred;
    for (size_t i = 0; i < n; ++i)
        luma[i] = lumOf(in, i);
    const GuidedGuide fineGuide(luma, w, h, std::max(1, radius / 3), .0004f);
    const GuidedGuide baseGuide(luma, w, h, radius, .0008f);
    std::vector<float> ch(n);
    for (int c = 0; c < 3; ++c) {
        for (size_t i = 0; i < n; ++i)
            ch[i] = in.px[i * 3 + c];
        auto fine = fineGuide.filter(ch);
        auto base = baseGuide.filter(ch);
        for (size_t i = 0; i < n; ++i) {
            if ((i & 4095) == 0)
                checkpoint();
            float m = mask[i];
            float lum = luma[i];
            float hl = std::min(1.0f, std::max(0.0f, (lum - 0.78f) / 0.17f));
            hl = hl * hl * (3 - 2 * hl);
            float amount = strength * m * (1.0f - 0.8f * hl);
            float fineKeep = 1.f - amount * (1.f - texture);
            float mediumKeep = 1.f - amount * (1.f - 0.35f * texture);
            out.px[i * 3 + c] = base[i] + (fine[i] - base[i]) * mediumKeep + (ch[i] - fine[i]) * fineKeep;
        }
    }
    return out;
}

Image smoothSkin(const Image &in, const std::vector<float> &mask,
                 float strength, float texture, int radius) {
    return smoothSkinImpl(in, mask, strength, texture, radius);
}

Image neutralGray(const Image &in, const std::vector<float> &mask, float amount) {
    int w = in.w, h = in.h;
    Image out = in;
    size_t n = (size_t)w * h;
    std::vector<float> luma(n), low;
    for (size_t i = 0; i < n; ++i)
        luma[i] = lumOf(in, i);
    boxBlur(luma, low, w, h, 40);
    for (size_t i = 0; i < n; ++i) {
        if ((i & 4095) == 0)
            checkpoint();
        float m = mask[i];
        if (m <= 0.01f)
            continue;
        float delta = (0.5f - low[i]) * amount * 0.5f * m;
        float ratio = 1.0f + delta / std::max(low[i], 0.08f);
        for (int c = 0; c < 3; ++c)
            out.px[i * 3 + c] = std::min(1.0f, std::max(0.0f, in.px[i * 3 + c] * ratio));
    }
    return out;
}

Image skinTone(const Image &in, const std::vector<float> &mask, int type, float amount) {
    Image out = in;
    size_t n = (size_t)in.w * in.h;
    for (size_t i = 0; i < n; ++i) {
        if ((i & 4095) == 0)
            checkpoint();
        float m = mask[i] * amount;
        if (m <= 0.003f)
            continue;
        float r = in.px[i * 3], g = in.px[i * 3 + 1], b = in.px[i * 3 + 2];
        float lum = 0.299f * r + 0.587f * g + 0.114f * b;
        float tr, tg, tb;
        switch (type) {
        case 0:
            tr = lum + (r - lum) * 0.72f;
            tg = lum + (g - lum) * 0.72f;
            tb = lum + (b - lum) * 0.72f;
            tr = tr * 1.06f + 0.015f;
            tg = tg * 1.06f + 0.015f;
            tb = tb * 1.06f + 0.015f;
            break;
        case 1:
            tr = r * 1.055f + 0.004f;
            tg = g * 0.992f;
            tb = b * 0.992f;
            break;
        case 2:
            tr = r * 0.985f;
            tg = g * 1.0f;
            tb = b * 1.045f;
            break;
        case 3:
            tr = r * 1.04f + 0.003f;
            tg = g * 1.0f;
            tb = b * 0.965f;
            break;
        default:
            tr = powf(std::min(1.0f, r * 1.02f), 0.92f);
            tg = powf(std::min(1.0f, g * 1.02f), 0.92f);
            tb = powf(std::min(1.0f, b * 1.02f), 0.92f);
            break;
        }
        float hl = std::min(1.0f, std::max(0.0f, (lum - 0.72f) / 0.22f));
        hl = hl * hl * (3 - 2 * hl);
        float hairW = smoothstepf(0.08f, 0.34f, lum);
        m *= (1.0f - 0.85f * hl) * hairW;
        out.px[i * 3] = std::min(1.0f, r + (tr - r) * m);
        out.px[i * 3 + 1] = std::min(1.0f, g + (tg - g) * m);
        out.px[i * 3 + 2] = std::min(1.0f, b + (tb - b) * m);
    }
    return out;
}

Image skinUnify(const Image &in, const std::vector<float> &mask, float strength, float faceWidth) {
    Image out = in;
    const size_t n = (size_t)in.w * in.h;
    std::vector<float> weight(n), cb(n), cr(n), norm, cbLow, crLow;
    for (size_t i = 0; i < n; ++i) {
        float y = lumOf(in, i);
        weight[i] = mask[i] * smoothstepf(.08f, .34f, y) * (1.f - smoothstepf(.72f, .94f, y));
        cb[i] = (in.px[i * 3 + 2] - y) / 1.772f * weight[i];
        cr[i] = (in.px[i * 3] - y) / 1.402f * weight[i];
    }
    int r = scaledRadius(faceWidth, 32);
    boxBlur(weight, norm, in.w, in.h, r);
    boxBlur(cb, cbLow, in.w, in.h, r);
    boxBlur(cr, crLow, in.w, in.h, r);
    for (size_t i = 0; i < n; ++i) {
        if (weight[i] <= .001f || norm[i] <= .001f)
            continue;
        float y = lumOf(in, i), u = (in.px[i * 3 + 2] - y) / 1.772f, v = (in.px[i * 3] - y) / 1.402f;
        float k = std::clamp(strength, 0.f, 1.f) * weight[i];
        u += (cbLow[i] / norm[i] - u) * k;
        v += (crLow[i] / norm[i] - v) * k;
        out.px[i * 3] = std::clamp(y + 1.402f * v, 0.f, 1.f);
        out.px[i * 3 + 1] = std::clamp(y - .344136f * u - .714136f * v, 0.f, 1.f);
        out.px[i * 3 + 2] = std::clamp(y + 1.772f * u, 0.f, 1.f);
    }
    return out;
}

Image skinFinish(const Image &in, const std::vector<float> &mask,
                 float matte, float clarity, float faceWidth) {
    int w = in.w, h = in.h;
    size_t n = (size_t)w * h;
    Image out = in;
    std::vector<float> luma(n);
    for (size_t i = 0; i < n; ++i)
        luma[i] = lumOf(in, i);
    if (matte > 0.003f) {
        auto base = guidedFilter(luma, luma, w, h, scaledRadius(faceWidth, 5), 0.0004f);
        for (size_t i = 0; i < n; ++i) {
            if ((i & 4095) == 0)
                checkpoint();
            float lum = luma[i];
            float hw = smoothstepf(0.08f, 0.34f, lum);
            float m = mask[i] * hw;
            float hl = std::min(1.0f, std::max(0.0f, (lum - 0.55f) / 0.35f));
            hl = hl * hl * (3 - 2 * hl);
            float k = matte * m * hl;
            float ratio = 1.f - std::max(0.f, lum - base[i]) * k * .8f / std::max(lum, .001f);
            for (int c = 0; c < 3; ++c)
                out.px[i * 3 + c] *= ratio;
        }
    }
    if (fabsf(clarity) > 0.003f) {
        Image blurIm;
        boxBlur3(out, blurIm, scaledRadius(faceWidth, 24));
        for (size_t i = 0; i < n; ++i) {
            if ((i & 4095) == 0)
                checkpoint();
            float m = mask[i] * clarity * 0.65f;
            if (fabsf(m) <= 0.003f)
                continue;
            for (int c = 0; c < 3; ++c) {
                float d = out.px[i * 3 + c] - blurIm.px[i * 3 + c];
                float v = out.px[i * 3 + c] + d * m;
                out.px[i * 3 + c] = std::min(1.0f, std::max(0.0f, v));
            }
        }
    }
    return out;
}


}

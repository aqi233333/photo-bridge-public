#include <algorithm>
#include <android/bitmap.h>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <jni.h>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "pb_dehaze.h"
#include "pb_hsl.h"
#include "pb_log.h"
#include "pb_local_tone.h"
#include "pb_mask.h"
#include "pb_pixel_ops.h"
#include "pb_skin.h"
#include "viewport_raster.h"

namespace {

template <typename F>
void parallelRows(int h, F &&fn) {
    const unsigned hw = std::thread::hardware_concurrency();
    const int n = (int)std::min<unsigned>(hw == 0u ? 1u : hw, 8u);
    if (n <= 1 || h < 128) {
        fn(0, h);
        return;
    }
    const int chunk = (h + n - 1) / n;
    std::vector<std::thread> pool;
    pool.reserve((size_t)n);
    for (int t = 0; t < n; ++t) {
        const int y0 = t * chunk;
        const int y1 = std::min(h, y0 + chunk);
        if (y0 >= y1)
            break;
        pool.emplace_back([&fn, y0, y1]() { fn(y0, y1); });
    }
    for (auto &th : pool)
        th.join();
}

using pb::clamp01;
using pb::clampd;
using pb::luma709;

void gaussianBlur1D(const float *src, float *dst, int n, int stride, const std::vector<float> &k) {
    const int r = (int)k.size() / 2;
    for (int i = 0; i < n; ++i) {
        double acc = 0;
        for (int t = -r; t <= r; ++t) {
            int j = i + t;
            if (j < 0)
                j = 0;
            if (j >= n)
                j = n - 1;
            acc += src[(size_t)j * stride] * k[t + r];
        }
        dst[(size_t)i * stride] = (float)acc;
    }
}
void blurPlane(const std::vector<float> &src, std::vector<float> &dst, int w, int h, double sigma) {
    int r = std::max(1, (int)std::lround(sigma * 3));
    std::vector<float> k(2 * r + 1);
    double s2 = 2 * sigma * sigma, sum = 0;
    for (int i = -r; i <= r; ++i) {
        double v = std::exp(-(double)i * i / s2);
        k[i + r] = (float)v;
        sum += v;
    }
    for (auto &v : k)
        v = (float)(v / sum);
    std::vector<float> tmp(src.size());
    for (int y = 0; y < h; ++y)
        gaussianBlur1D(&src[(size_t)y * w], &tmp[(size_t)y * w], w, 1, k);
    for (int x = 0; x < w; ++x)
        gaussianBlur1D(&tmp[x], &dst[x], h, w, k);
}
void unsharpMask(uint32_t *px, int w, int h, double amount, double sigma, double threshold) {
    std::vector<float> Y((size_t)w * h), B((size_t)w * h);
    for (size_t i = 0; i < Y.size(); ++i) {
        uint32_t p = px[i];
        float r = ((p >> 16) & 0xFF) / 255.f, g = ((p >> 8) & 0xFF) / 255.f, b = (p & 0xFF) / 255.f;
        Y[i] = luma709(r, g, b);
    }
    blurPlane(Y, B, w, h, sigma);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            size_t j = (size_t)y * w + x;
            double d = Y[j] - B[j];
            if (std::fabs(d) < threshold)
                continue;
            d -= (d > 0 ? threshold : -threshold);
            double Yb = std::max((double)Y[j], 1e-4);
            double f = (Y[j] + amount * d) / Yb;
            uint32_t p = px[j];
            int r = (int)std::lround(clampd(((p >> 16) & 0xFF) / 255.f * f, 0.0, 1.0) * 255.0);
            int g = (int)std::lround(clampd(((p >> 8) & 0xFF) / 255.f * f, 0.0, 1.0) * 255.0);
            int b = (int)std::lround(clampd((p & 0xFF) / 255.f * f, 0.0, 1.0) * 255.0);
            px[j] = ((uint32_t)r << 16) | ((uint32_t)g << 8) | (uint32_t)b | (p & 0xFF000000u);
        }
}

void readHsl(JNIEnv *env, jdoubleArray arr, pb::HslParams &hp) {
    if (arr == nullptr)
        return;
    const jsize n = env->GetArrayLength(arr);
    if (n < 24)
        return;
    jdouble buf[24];
    env->GetDoubleArrayRegion(arr, 0, 24, buf);
    for (int i = 0; i < 8; ++i)
        for (int k = 0; k < 3; ++k)
            hp.v[i][k] = (float)buf[i * 3 + k];
}

}


struct Cube {
    int n = 0;
    std::vector<float> data;
};

static void cubeSample(const Cube &lut, double r, double g, double b, double out[3]) {
    out[0] = r;
    out[1] = g;
    out[2] = b;
    if (lut.n <= 0 || lut.data.empty())
        return;
    const int n = lut.n;
    const double scale = n - 1;
    double fi[3];
    int i0[3];
    double ft[3];
    const double in[3] = {r, g, b};
    for (int c = 0; c < 3; ++c) {
        fi[c] = clampd(in[c], 0.0, 1.0) * scale;
        i0[c] = (int)std::floor(fi[c]);
        if (i0[c] > n - 1)
            i0[c] = n - 1;
        ft[c] = fi[c] - i0[c];
    }
    double res[3] = {0, 0, 0};
    for (int cb = 0; cb < 2; ++cb)
        for (int cg = 0; cg < 2; ++cg)
            for (int cr = 0; cr < 2; ++cr) {
                int x = std::min(i0[0] + cr, n - 1);
                int y = std::min(i0[1] + cg, n - 1);
                int z = std::min(i0[2] + cb, n - 1);
                const float *p = &lut.data[((size_t)(z * n + y) * n + x) * 3];
                double wgt = (cb ? ft[2] : 1 - ft[2]) * (cg ? ft[1] : 1 - ft[1]) * (cr ? ft[0] : 1 - ft[0]);
                for (int c = 0; c < 3; ++c)
                    res[c] += p[c] * wgt;
            }
    out[0] = res[0];
    out[1] = res[1];
    out[2] = res[2];
}

static void applyLut(uint32_t *px, jsize n, const Cube &lut, double strength) {
    if (lut.n <= 0 || strength <= 0.0)
        return;
    for (jsize i = 0; i < n; ++i) {
        uint32_t v = px[i];
        double r = ((v >> 16) & 0xFF) / 255.0, g = ((v >> 8) & 0xFF) / 255.0, b = (v & 0xFF) / 255.0;
        double mapped[3];
        cubeSample(lut, r, g, b, mapped);
        r = r + (mapped[0] - r) * strength;
        g = g + (mapped[1] - g) * strength;
        b = b + (mapped[2] - b) * strength;
        px[i] = ((uint32_t)(uint8_t)std::lround(clampd(r, 0.0, 1.0) * 255.0) << 16) | ((uint32_t)(uint8_t)std::lround(clampd(g, 0.0, 1.0) * 255.0) << 8) | (uint32_t)(uint8_t)std::lround(clampd(b, 0.0, 1.0) * 255.0) | (v & 0xFF000000u);
    }
}

static void applyLutMasked(uint32_t *px, int w, int h, const Cube &lut, double amount,
                           const std::vector<float> &alpha, int aw, int ah) {
    if (lut.n <= 0 || amount <= 0.0 || w <= 0 || h <= 0)
        return;
    const bool hasMask = !alpha.empty() && aw > 0 && ah > 0 && (int)alpha.size() >= aw * ah;
    const double invW = w > 1 ? 1.0 / (w - 1) : 0.0;
    const double invH = h > 1 ? 1.0 / (h - 1) : 0.0;
    const jsize n = (jsize)w * h;
    for (jsize i = 0; i < n; ++i) {
        double k = amount;
        if (hasMask) {
            const int x = (int)(i % w);
            const int y = (int)(i / w);
            const double fx = x * invW * (aw - 1);
            const double fy = y * invH * (ah - 1);
            const int x0 = std::min((int)fx, aw - 1), y0 = std::min((int)fy, ah - 1);
            const int x1 = std::min(x0 + 1, aw - 1), y1 = std::min(y0 + 1, ah - 1);
            const double tx = fx - x0, ty = fy - y0;
            const double a00 = alpha[(size_t)y0 * aw + x0], a10 = alpha[(size_t)y0 * aw + x1];
            const double a01 = alpha[(size_t)y1 * aw + x0], a11 = alpha[(size_t)y1 * aw + x1];
            const double a = (a00 * (1 - tx) + a10 * tx) * (1 - ty) + (a01 * (1 - tx) + a11 * tx) * ty;
            k *= a;
        }
        if (k <= 0.0)
            continue;
        if (k > 1.5)
            k = 1.5;
        const uint32_t v = px[i];
        double r = ((v >> 16) & 0xFF) / 255.0, g = ((v >> 8) & 0xFF) / 255.0, b = (v & 0xFF) / 255.0;
        double mapped[3];
        cubeSample(lut, r, g, b, mapped);
        r = r + (mapped[0] - r) * k;
        g = g + (mapped[1] - g) * k;
        b = b + (mapped[2] - b) * k;
        px[i] = ((uint32_t)(uint8_t)std::lround(clampd(r, 0.0, 1.0) * 255.0) << 16) | ((uint32_t)(uint8_t)std::lround(clampd(g, 0.0, 1.0) * 255.0) << 8) | (uint32_t)(uint8_t)std::lround(clampd(b, 0.0, 1.0) * 255.0) | (v & 0xFF000000u);
    }
}

static void applyPixels(
        JNIEnv *env, uint32_t *u, jint w, jint h,
        jdouble exposure, jdouble temperature, jdouble tint,
        jdouble blackPoint, jdouble whitePoint, jdouble gamma,
        jdouble contrast, jdouble saturation, jdouble vibrance,
        jdouble sharpen, jint monochrome,
        jdouble highlights, jdouble shadows, jdouble fade,
        jdouble dehaze, jdouble clarity, jdouble vignette, jdouble denoise, jdouble lightLift,
        jdouble portraitLift, jfloatArray jFaces, jint faceCount,
        jfloatArray jScopeMask, jint scopeSize,
        jdoubleArray jHsl,
        jfloatArray jMasks, jint maskCount,
        jfloatArray jLutData, jint lutSize, jdouble lutStrength,
        jfloatArray jCmLut, jint cmSize, jdouble cmAmount,
        jfloatArray jCmAlpha, jint cmAlphaW, jint cmAlphaH, jbyteArray brushWeights = nullptr,
        const double *curve = nullptr, int curveSize = 0,
        const double *channelCurves = nullptr, int channelCurveSize = 0) {

    pb::Params p;
    p.exposure = exposure;
    p.temperature = temperature;
    p.tint = tint;
    p.blackPoint = blackPoint;
    p.whitePoint = whitePoint;
    p.gamma = gamma;
    p.contrast = contrast;
    p.saturation = saturation;
    p.vibrance = vibrance;
    p.sharpen = sharpen;
    p.monochrome = monochrome;
    p.fade = fade;

    pb::LocalToneParams lp;
    lp.highlights = (float)highlights;
    lp.shadows = (float)shadows;
    lp.clarity = (float)clarity;

    pb::HslParams hp;
    readHsl(env, jHsl, hp);

    std::vector<pb::Mask> masks;
    if (jMasks != nullptr && maskCount > 0) {
        const jsize len = env->GetArrayLength(jMasks);
        const int n = std::min((int)maskCount, (int)(len / pb::kMaskFloats));
        if (n > 0) {
            std::vector<float> buf((size_t)len);
            env->GetFloatArrayRegion(jMasks, 0, len, buf.data());
            masks.resize(n);
            for (int i = 0; i < n; ++i) {
                const float *a = &buf[(size_t)i * pb::kMaskFloats];
                pb::Mask &m = masks[i];
                m.type = (int)a[0];
                if (m.type == 3) {
                    m.brush.resize(65536);
                    env->GetByteArrayRegion(brushWeights, i * 65536, 65536, reinterpret_cast<jbyte *>(m.brush.data()));
                }
                m.cx = a[1];
                m.cy = a[2];
                m.rx = a[3];
                m.ry = a[4];
                m.feather = a[5];
                m.angle = a[6];
                m.amount = a[7];
                m.exposure = a[8];
                m.temperature = a[9];
                m.tint = a[10];
                m.saturation = a[11];
                m.highlights = a[12];
                m.shadows = a[13];
            }
        }
    }

    const jsize n = (jsize)((size_t)w * h);

    if (denoise > 0.01 && n > 0) {
        std::vector<uint32_t> src((size_t)n);
        std::memcpy(src.data(), u, (size_t)n * sizeof(uint32_t));
        pb::bilateralDenoise(src.data(), u, w, h, (float)(denoise / 100.0));
    }

    const auto cellWeight = [w, h](int x, int y, int cols, int rows) {
        const int width = x == cols - 1 ? w - x * 4 : 4;
        const int height = y == rows - 1 ? h - y * 4 : 4;
        return 1.f / float(width * height);
    };
    pb::DehazeCtx dh;
    if (dehaze > 0.01) {
        const int S = 4;
        const int dw = std::max(1, w / S), dhh = std::max(1, h / S);
        std::vector<float> small((size_t)dw * dhh * 3, 0.f);
        for (int y = 0; y < h; ++y) {
            const int gy = std::min(y / S, dhh - 1);
            for (int x = 0; x < w; ++x) {
                const uint32_t v = u[(size_t)y * w + x];
                float *dst = &small[((size_t)gy * dw + std::min(x / S, dw - 1)) * 3];
                dst[0] += ((v >> 16) & 0xFF) / 255.f;
                dst[1] += ((v >> 8) & 0xFF) / 255.f;
                dst[2] += (v & 0xFF) / 255.f;
            }
        }
        for (int y = 0; y < dhh; ++y) {
            for (int x = 0; x < dw; ++x) {
                const size_t i = (size_t)y * dw + x;
                const float weight = cellWeight(x, y, dw, dhh);
                for (int c = 0; c < 3; ++c) small[i * 3 + c] *= weight;
            }
        }
        pb::buildDehaze(small, dw, dhh, (float)(dehaze / 100.0), dh);
    }

    pb::ToneLut lut;
    lut.build(p, curve, curveSize, channelCurves, channelCurveSize);
    parallelRows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < w; ++x) {
                const size_t i = (size_t)y * w + x;
                const uint32_t v = u[i];
                float c[3] = {((v >> 16) & 0xFF) / 255.f, ((v >> 8) & 0xFF) / 255.f, (v & 0xFF) / 255.f};
                if (dh.ok) {
                    const float fx = (x + 0.5f) / 4.f - 0.5f, fy = (y + 0.5f) / 4.f - 0.5f;
                    const float t = pb::sampleGain(dh.t, dh.tw, dh.th, fx, fy);
                    pb::applyDehaze(c, t, dh.A, dh.strength);
                }
                pb::toneOpFast(c, lut);
                u[i] = ((uint32_t)(uint8_t)std::lround(clamp01(c[0]) * 255.f) << 16) | ((uint32_t)(uint8_t)std::lround(clamp01(c[1]) * 255.f) << 8) | (uint32_t)(uint8_t)std::lround(clamp01(c[2]) * 255.f) | (v & 0xFF000000u);
            }
        }
    });

    std::vector<float> gain, liftGain;
    int gw = 0, gh = 0;
    bool hasLocal = pb::localToneActive(lp);
    const bool wantLift = lightLift > 0.01 || portraitLift > 0.01;
    bool hasLift = false;
    if (hasLocal || wantLift) {
        const int S = 4;
        gw = std::max(1, w / S);
        gh = std::max(1, h / S);
        std::vector<float> Ys((size_t)gw * gh, 0.f);
        for (int y = 0; y < h; ++y) {
            int gy = std::min(y / S, gh - 1);
            for (int x = 0; x < w; ++x) {
                uint32_t v = u[(size_t)y * w + x];
                float r = ((v >> 16) & 0xFF) / 255.f, g = ((v >> 8) & 0xFF) / 255.f, b = (v & 0xFF) / 255.f;
                Ys[(size_t)gy * gw + std::min(x / S, gw - 1)] += luma709(r, g, b);
            }
        }
        for (int y = 0; y < gh; ++y) {
            for (int x = 0; x < gw; ++x) {
                const size_t i = (size_t)y * gw + x;
                const float weight = cellWeight(x, y, gw, gh);
                Ys[i] *= weight;
            }
        }
        if (hasLocal)
            hasLocal = pb::buildGainFromSmall(Ys, gw, gh, lp, gain);

        std::vector<float> faceW;
        if (portraitLift > 0.01 && jFaces != nullptr && faceCount > 0) {
            const jsize flen = env->GetArrayLength(jFaces);
            const int fn = std::min((int)faceCount, (int)(flen / 4));
            if (fn > 0) {
                std::vector<float> fb((size_t)flen);
                env->GetFloatArrayRegion(jFaces, 0, flen, fb.data());
                faceW.assign((size_t)gw * gh, 0.f);
                for (int gy2 = 0; gy2 < gh; ++gy2) {
                    for (int gx2 = 0; gx2 < gw; ++gx2) {
                        const float px = (gx2 + 0.5f) / (float)gw, py = (gy2 + 0.5f) / (float)gh;
                        float wmax = 0.f;
                        for (int f = 0; f < fn; ++f) {
                            const float *b = &fb[(size_t)f * 4];
                            const float dx = (px - b[0]) / std::max(b[2], 1e-3f);
                            const float dy = (py - b[1]) / std::max(b[3], 1e-3f);
                            const float d = std::sqrt(dx * dx + dy * dy);
                            wmax = std::max(wmax, 1.f - pb::smoothstepf(0.85f, 1.25f, d));
                        }
                        faceW[(size_t)gy2 * gw + gx2] = wmax;
                    }
                }
            }
        }
        if (lightLift > 0.01)
            hasLift = pb::buildLightLift(Ys, gw, gh, (float)lightLift, liftGain,
                                         faceW.empty() ? nullptr : &faceW);
        if (portraitLift > 0.01) {
            std::vector<float> skin((size_t)gw * gh, 0.f);
            {
                std::vector<float> rgbSmall((size_t)gw * gh * 3, 0.f);
                for (int y = 0; y < h; ++y) {
                    const int gy2 = std::min(y / 4, gh - 1);
                    for (int x = 0; x < w; ++x) {
                        const uint32_t v = u[(size_t)y * w + x];
                        float *d2 = &rgbSmall[((size_t)gy2 * gw + std::min(x / 4, gw - 1)) * 3];
                        d2[0] += ((v >> 16) & 0xFF) / 255.f;
                        d2[1] += ((v >> 8) & 0xFF) / 255.f;
                        d2[2] += (v & 0xFF) / 255.f;
                    }
                }
                for (size_t i = 0; i < (size_t)gw * gh; ++i) {
                    const float weight = cellWeight(i % gw, i / gw, gw, gh);
                    const float r = rgbSmall[i * 3] * weight;
                    const float g2 = rgbSmall[i * 3 + 1] * weight;
                    const float b2 = rgbSmall[i * 3 + 2] * weight;
                    skin[i] = pb::skinScore(r, g2, b2);
                }
                std::vector<float> sm;
                pb::boxBlur(skin, sm, gw, gh, std::max(2, std::min(gw, gh) / 45));
                skin.swap(sm);
            }
            std::vector<float> pw((size_t)gw * gh);
            int scopeDim = 0;
            if (jScopeMask != nullptr && scopeSize > 0) {
                int d = (int)std::lround(std::sqrt((double)scopeSize));
                if (d > 1 && d * d == scopeSize)
                    scopeDim = d;
            }
            const bool hasScope = scopeDim > 0;
            std::vector<float> scopeW;
            if (hasScope) {
                scopeW.resize((size_t)scopeSize);
                env->GetFloatArrayRegion(jScopeMask, 0, scopeSize, scopeW.data());
            }
            for (int gy2 = 0; gy2 < gh; ++gy2) {
                for (int gx2 = 0; gx2 < gw; ++gx2) {
                    const size_t i = (size_t)gy2 * gw + gx2;
                    if (hasScope) {
                        const float fx2 = (gx2 + 0.5f) / (float)gw * scopeDim - 0.5f;
                        const float fy2 = (gy2 + 0.5f) / (float)gh * scopeDim - 0.5f;
                        pw[i] = std::clamp(pb::sampleGain(scopeW, scopeDim, scopeDim, fx2, fy2), 0.f, 1.f);
                    } else {
                        const float sw = std::clamp(skin[i] * 3.0f, 0.f, 1.f);
                        pw[i] = faceW.empty() ? sw : std::clamp(faceW[i] * (0.30f + 0.70f * sw), 0.f, 1.f);
                    }
                }
            }
            if (hasScope) {
                std::vector<float> refined;
                pb::guidedFilterMask(Ys, pw, gw, gh,
                                     std::max(3, std::min(gw, gh) / 60), 8.0e-4f, refined);
                if (refined.size() == pw.size())
                    pw.swap(refined);
            }
            std::vector<float> pg;
            if (pb::buildLightLift(Ys, gw, gh, (float)portraitLift, pg, &pw)) {
                if (hasLift) {
                    for (size_t i = 0; i < pg.size() && i < liftGain.size(); ++i)
                        liftGain[i] *= pg[i];
                } else {
                    liftGain.swap(pg);
                    hasLift = true;
                }
            }
        }
    }

    pb::HslLut hlut;
    const bool useHsl = hp.active();
    if (useHsl)
        hlut.build(hp);
    const float invS = 1.f / 4.f;
    parallelRows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < w; ++x) {
                size_t i = (size_t)y * w + x;
                uint32_t v = u[i];
                float c[3] = {((v >> 16) & 0xFF) / 255.f, ((v >> 8) & 0xFF) / 255.f, (v & 0xFF) / 255.f};
                if (hasLocal || hasLift) {
                    float g = 1.f;
                    const float fx = (x + 0.5f) * invS - 0.5f, fy = (y + 0.5f) * invS - 0.5f;
                    if (hasLocal)
                        g *= pb::sampleGain(gain, gw, gh, fx, fy);
                    if (hasLift)
                        g *= pb::sampleGain(liftGain, gw, gh, fx, fy);
                    pb::applyGain(c, g);
                }
                pb::colorOp(c, p);
                if (useHsl)
                    hlut.apply(c[0], c[1], c[2]);
                for (const auto &m : masks) {
                    if (!pb::maskActive(m))
                        continue;
                    const float mw = pb::maskWeight(m, (x + 0.5f) / (float)w, (y + 0.5f) / (float)h);
                    if (mw > 0.002f)
                        pb::applyMaskAdjust(c, m, mw * m.amount);
                }
                if (vignette != 0.0) {
                    const float vg = pb::vignetteGain(x, y, w, h, (float)vignette);
                    for (int cc = 0; cc < 3; ++cc)
                        c[cc] = std::clamp(c[cc] * vg, 0.f, 1.f);
                }
                u[i] = ((uint32_t)(uint8_t)std::lround(clamp01(c[0]) * 255.f) << 16) | ((uint32_t)(uint8_t)std::lround(clamp01(c[1]) * 255.f) << 8) | (uint32_t)(uint8_t)std::lround(clamp01(c[2]) * 255.f) | (v & 0xFF000000u);
            }
        }
    });

    if (jCmLut != nullptr && cmSize > 0 && cmAmount > 0.0) {
        Cube cm;
        cm.n = cmSize;
        const jsize cmLen = env->GetArrayLength(jCmLut);
        if (cmLen == (jsize)cmSize * cmSize * cmSize * 3) {
            cm.data.resize((size_t)cmLen);
            env->GetFloatArrayRegion(jCmLut, 0, cmLen, cm.data.data());
            std::vector<float> alpha;
            if (jCmAlpha != nullptr && cmAlphaW > 0 && cmAlphaH > 0) {
                const jsize alen = env->GetArrayLength(jCmAlpha);
                if (alen == (jsize)cmAlphaW * cmAlphaH) {
                    alpha.resize((size_t)alen);
                    env->GetFloatArrayRegion(jCmAlpha, 0, alen, alpha.data());
                }
            }
            applyLutMasked(u, (int)w, (int)h, cm, cmAmount, alpha, cmAlphaW, cmAlphaH);
        }
    }

    if (jLutData != nullptr && lutSize > 0 && lutStrength > 0.0) {
        Cube cube;
        cube.n = lutSize;
        jsize len = env->GetArrayLength(jLutData);
        if (len == (jsize)lutSize * lutSize * lutSize * 3) {
            cube.data.resize((size_t)len);
            env->GetFloatArrayRegion(jLutData, 0, len, cube.data.data());
            applyLut(u, n, cube, lutStrength);
        }
    }

    if (p.sharpen > 0.01) {
        double amount = p.sharpen / 100.0;
        double sigma = 1.0 + amount;
        unsharpMask(u, w, h, amount, sigma, 0.004);
    }
}

namespace {
struct PixelLease {
    JNIEnv *env;
    jobject bitmap;
    uint32_t *pixels;
    size_t count;
    bool premultiplied;
    PixelLease(JNIEnv *e, jobject b, void *p, const AndroidBitmapInfo &info)
        : env(e), bitmap(b), pixels(static_cast<uint32_t *>(p)),
          count(static_cast<size_t>(info.width) * info.height),
          premultiplied((info.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) == ANDROID_BITMAP_FLAGS_ALPHA_PREMUL) {
        for (size_t i = 0; i < count; ++i) {
            uint32_t v = pixels[i];
            unsigned a = v >> 24, r = v & 255, g = (v >> 8) & 255, b2 = (v >> 16) & 255;
            if (premultiplied && a < 255) {
                r = a ? std::min(255u, (r * 255 + a / 2) / a) : 0;
                g = a ? std::min(255u, (g * 255 + a / 2) / a) : 0;
                b2 = a ? std::min(255u, (b2 * 255 + a / 2) / a) : 0;
            }
            pixels[i] = (a << 24) | (r << 16) | (g << 8) | b2;
        }
    }
    ~PixelLease() {
        jthrowable pending = env->ExceptionOccurred();
        if (pending)
            env->ExceptionClear();
        for (size_t i = 0; i < count; ++i) {
            uint32_t v = pixels[i];
            unsigned a = v >> 24, r = (v >> 16) & 255, g = (v >> 8) & 255, b = v & 255;
            if (premultiplied && a < 255) {
                r = (r * a + 127) / 255;
                g = (g * a + 127) / 255;
                b = (b * a + 127) / 255;
            }
            pixels[i] = (a << 24) | (b << 16) | (g << 8) | r;
        }
        AndroidBitmap_unlockPixels(env, bitmap);
        if (pending) {
            if (env->ExceptionCheck())
                env->ExceptionClear();
            env->Throw(pending);
            env->DeleteLocalRef(pending);
        }
    }
};
}
static constexpr int kToneParams = 19;
static constexpr int kHslParams = 24;
static constexpr int kCurveParams = 1024;
static constexpr int kChannelCurveParams = 3 * kCurveParams;
static constexpr int kWireParams = kToneParams + kHslParams + kCurveParams + kChannelCurveParams;
static constexpr int kSharpenIndex = 9;
static jint applyValidated(JNIEnv *env, jobject bitmap, jdoubleArray parameters, jfloatArray localMasks, jbyteArray brushWeights = nullptr,
                           bool deferSharpen = false) {
    if (!localMasks)
        return -1;
    const jsize localLength = env->GetArrayLength(localMasks);
    if (localLength > 8 * 14 || localLength % 14)
        return -1;
    float local[8 * 14]{};
    env->GetFloatArrayRegion(localMasks, 0, localLength, local);
    if (env->ExceptionCheck())
        return -1;
    const float maskLo[14] = {0, 0, 0, .0001f, .0001f, 0, -180, 0, -2, -100, -100, -100, -100, -100};
    if (brushWeights && env->GetArrayLength(brushWeights) != (localLength / 14) * 65536)
        return -1;
    const float maskHi[14] = {brushWeights ? 3.f : 2.f, 1, 1, 1, 1, .99f, 180, 1, 2, 100, 100, 100, 100, 100};
    for (int i = 0; i < localLength; ++i)
        if (!std::isfinite(local[i]) || local[i] < maskLo[i % 14] || local[i] > maskHi[i % 14] || (i % 14 == 0 && local[i] != std::floor(local[i])))
            return -2;
    if (!bitmap || !parameters || env->GetArrayLength(parameters) != kWireParams)
        return -1;
    double p[kWireParams];
    env->GetDoubleArrayRegion(parameters, 0, kWireParams, p);
    if (env->ExceptionCheck())
        return -1;
    const double lo[kToneParams] = {-5, -100, -100, 0, .51, .5, -100, 0, 0, 0, 0, -100, -100, 0, 0, 0, -100, 0, 0};
    const double hi[kToneParams] = {5, 100, 100, .49, 1, 2, 100, 2, 100, 200, 1, 100, 100, .5, 100, 100, 100, 100, 100};
    for (int i = 0; i < kWireParams; ++i) {
        const bool curveIndex = i >= kToneParams + kHslParams;
        const double lower = i < kToneParams ? lo[i] : (curveIndex ? 0.0 : -100.0);
        const double upper = i < kToneParams ? hi[i] : (curveIndex ? 1.0 : 100.0);
        if (!std::isfinite(p[i]) || p[i] < lower || p[i] > upper)
            return -2;
    }
    if (p[10] != 0 && p[10] != 1)
        return -2;
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS)
        return -3;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0 ||
        info.stride != static_cast<uint64_t>(info.width) * 4 || static_cast<uint64_t>(info.width) * info.height > 100000000)
        return -3;
    jdoubleArray hsl = env->NewDoubleArray(kHslParams);
    if (!hsl)
        return -4;
    env->SetDoubleArrayRegion(hsl, 0, kHslParams, p + kToneParams);
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(hsl);
        return -4;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        env->DeleteLocalRef(hsl);
        return -5;
    }
    if (!pixels) {
        AndroidBitmap_unlockPixels(env, bitmap);
        env->DeleteLocalRef(hsl);
        return -5;
    }
    int result = 0;
    {
        PixelLease lease(env, bitmap, pixels, info);
        try {
            applyPixels(env, lease.pixels, info.width, info.height,
                        p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], deferSharpen ? 0.0 : p[kSharpenIndex], static_cast<int>(p[10]),
                        p[11], p[12], p[13], p[14], p[15], p[16], p[17], p[18],
                        0, nullptr, 0, nullptr, 0, hsl, localMasks, localLength / 14, nullptr, 0, 0, nullptr, 0, 0, nullptr, 0, 0, brushWeights,
                        p + kToneParams + kHslParams, kCurveParams,
                        p + kToneParams + kHslParams + kCurveParams, kCurveParams);
            if (env->ExceptionCheck())
                result = -6;
        } catch (...) {
            PB_LOGE("PBColor", "applyValidated render failed");
            result = -6;
        }
    }
    env->DeleteLocalRef(hsl);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeApply(JNIEnv *env, jclass, jobject bitmap, jdoubleArray parameters, jfloatArray localMasks) {
    return applyValidated(env, bitmap, parameters, localMasks);
}
extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeApplyBrush(JNIEnv *env, jclass, jobject bitmap, jdoubleArray parameters, jfloatArray localMasks, jbyteArray weights) {
    if (!weights)
        return -1;
    return applyValidated(env, bitmap, parameters, localMasks, weights);
}
static jint applyBitmapLut(JNIEnv *env, jobject bitmap, jint size, jfloatArray samples, jdouble amount) {
    if (!bitmap || !samples || size < 2 || size > 65 || !std::isfinite(amount) || amount < 0 || amount > 1 ||
        env->GetArrayLength(samples) != size * size * size * 3)
        return -1;
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 || info.stride != static_cast<uint64_t>(info.width) * 4 ||
        static_cast<uint64_t>(info.width) * info.height > 100000000)
        return -3;
    Cube cube;
    cube.n = size;
    try {
        cube.data.resize(static_cast<size_t>(size) * size * size * 3);
    } catch (...) {
        PB_LOGE("PBColor", "applyBitmapLut allocation failed");
        return -4;
    }
    env->GetFloatArrayRegion(samples, 0, static_cast<jsize>(cube.data.size()), cube.data.data());
    if (env->ExceptionCheck())
        return -1;
    for (float value : cube.data)
        if (!std::isfinite(value))
            return -2;
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        return -5;
    if (!pixels) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return -5;
    }
    PixelLease lease(env, bitmap, pixels, info);
    applyLut(lease.pixels, static_cast<jsize>(lease.count), cube, amount);
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeLut(JNIEnv *env, jclass, jobject bitmap, jint size, jfloatArray samples, jdouble amount) {
    return applyBitmapLut(env, bitmap, size, samples, amount);
}

namespace {
bool matchBitmapInfo(JNIEnv *env, jobject bitmap, AndroidBitmapInfo &info) {
    return bitmap && AndroidBitmap_getInfo(env, bitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
           info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && info.width && info.height &&
           info.stride == uint64_t(info.width) * 4 && uint64_t(info.width) * info.height <= 100000000;
}
}
extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeMatch(JNIEnv *env, jclass, jobject bitmap, jfloatArray samples, jdouble amount, jfloatArray mask, jint aw, jint ah) {
    if (!samples || !mask || env->GetArrayLength(samples) != 33 * 33 * 33 * 3 || !std::isfinite(amount) || amount < 0 || amount > 1.5 ||
        !((aw == 0 && ah == 0) || (aw > 0 && aw <= 512 && ah > 0 && ah <= 512)) || env->GetArrayLength(mask) != aw * ah)
        return -1;
    AndroidBitmapInfo info{};
    if (!matchBitmapInfo(env, bitmap, info))
        return -3;
    try {
        Cube cube;
        cube.n = 33;
        cube.data.resize(33 * 33 * 33 * 3);
        env->GetFloatArrayRegion(samples, 0, cube.data.size(), cube.data.data());
        std::vector<float> alpha(aw * ah);
        if (!alpha.empty())
            env->GetFloatArrayRegion(mask, 0, alpha.size(), alpha.data());
        if (env->ExceptionCheck())
            return -4;
        for (float v : cube.data)
            if (!std::isfinite(v) || v < 0 || v > 1)
                return -2;
        for (float v : alpha)
            if (!std::isfinite(v) || v < 0 || v > 1)
                return -2;
        void *pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            return -5;
        if (!pixels) {
            AndroidBitmap_unlockPixels(env, bitmap);
            return -5;
        }
        PixelLease lease(env, bitmap, pixels, info);
        applyLutMasked(lease.pixels, info.width, info.height, cube, amount, alpha, aw, ah);
        return 0;
    } catch (const std::bad_alloc &) {
        PB_LOGE("PBColor", "legacy color render out of memory");
        return -4;
    } catch (...) {
        PB_LOGE("PBColor", "legacy color render failed");
        return -6;
    }
}
static jint sharpenBitmap(JNIEnv *env, jobject bitmap, jdouble sharpen) {
    if (!std::isfinite(sharpen) || sharpen < 0 || sharpen > 200)
        return -2;
    AndroidBitmapInfo info{};
    if (!matchBitmapInfo(env, bitmap, info))
        return -3;
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        return -5;
    if (!pixels) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return -5;
    }
    PixelLease lease(env, bitmap, pixels, info);
    try {
        if (sharpen > 0.01) {
            double amount = sharpen / 100.0;
            unsharpMask(lease.pixels, info.width, info.height, amount, 1.0 + amount, 0.004);
        }
        return 0;
    } catch (const std::bad_alloc &) {
        PB_LOGE("PBColor", "legacy color render out of memory");
        return -4;
    } catch (...) {
        PB_LOGE("PBColor", "legacy color render failed");
        return -6;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeSharpen(JNIEnv *env, jclass, jobject bitmap, jdouble sharpen) {
    return sharpenBitmap(env, bitmap, sharpen);
}

namespace {
void recycleCpuBitmap(JNIEnv *env, jobject bitmap, jmethodID recycle) {
    jthrowable pending = env->ExceptionOccurred();
    if (pending) env->ExceptionClear();
    env->CallVoidMethod(bitmap, recycle);
    if (pending) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->Throw(pending);
        env->DeleteLocalRef(pending);
    }
}

struct CpuWorkingBitmap {
    JNIEnv *env;
    jobject initial;
    jobject bitmap;
    jmethodID recycle;

    void replace(jobject replacement) {
        if (env->IsSameObject(bitmap, replacement)) {
            env->DeleteLocalRef(replacement);
        } else {
            recycleCpuBitmap(env, bitmap, recycle);
            if (bitmap != initial) env->DeleteLocalRef(bitmap);
            bitmap = replacement;
        }
    }

    jobject finish() { return std::exchange(bitmap, initial); }

    ~CpuWorkingBitmap() {
        if (bitmap != initial) {
            recycleCpuBitmap(env, bitmap, recycle);
            env->DeleteLocalRef(bitmap);
        }
    }
};
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeRunPipeline(JNIEnv *env, jclass, jobject bitmap,
    jdoubleArray tone, jboolean hasWarp, jintArray lutSizes, jdoubleArray lutAmounts,
    jintArray viewportGeometry, jdoubleArray viewportBounds, jboolean viewportHasAspect, jobject adapters) {
    constexpr jsize maxLuts = 8;
    if (!bitmap || !tone || !lutSizes || !lutAmounts || !adapters || env->GetArrayLength(tone) != kWireParams)
        return nullptr;
    const auto length = env->GetArrayLength(lutSizes);
    if (length > maxLuts || env->GetArrayLength(lutAmounts) != length) return nullptr;
    jint sizes[maxLuts]{};
    jdouble amounts[maxLuts]{};
    double sharpen = 0;
    env->GetIntArrayRegion(lutSizes, 0, length, sizes);
    env->GetDoubleArrayRegion(lutAmounts, 0, length, amounts);
    env->GetDoubleArrayRegion(tone, kSharpenIndex, 1, &sharpen);
    if (env->ExceptionCheck()) return nullptr;

    const auto adapterType = env->GetObjectClass(adapters);
    if (!adapterType) return nullptr;
    const auto current = env->GetMethodID(adapterType, "current", "()Z");
    if (!current) return nullptr;
    const auto base = env->GetMethodID(adapterType, "applyBase", "(Landroid/graphics/Bitmap;)V");
    if (!base) return nullptr;
    const auto warp = env->GetMethodID(adapterType, "warp", "(Landroid/graphics/Bitmap;)Landroid/graphics/Bitmap;");
    if (!warp) return nullptr;
    const auto lut = env->GetMethodID(adapterType, "lut", "(I)[F");
    if (!lut) return nullptr;
    const auto fail = env->GetMethodID(adapterType, "fail", "(II)V");
    if (!fail) return nullptr;
    env->DeleteLocalRef(adapterType);

    const auto bitmapType = env->GetObjectClass(bitmap);
    if (!bitmapType) return nullptr;
    const auto recycle = env->GetMethodID(bitmapType, "recycle", "()V");
    env->DeleteLocalRef(bitmapType);
    if (!recycle) return nullptr;

    const auto checkpoint = [&] {
        if (env->ExceptionCheck()) return false;
        if (env->CallBooleanMethod(adapters, current) == JNI_TRUE && !env->ExceptionCheck()) return true;
        if (!env->ExceptionCheck()) {
            const auto cancellation = env->FindClass("java/util/concurrent/CancellationException");
            if (cancellation) env->ThrowNew(cancellation, "CPU render cancelled");
        }
        return false;
    };
    const auto check = [&](int stage, int status) {
        if (env->ExceptionCheck()) return false;
        if (status == 0) return true;
        env->CallVoidMethod(adapters, fail, stage, status);
        return false;
    };
    CpuWorkingBitmap work{env, bitmap, bitmap, recycle};
    if (!checkpoint()) return nullptr;
    env->CallVoidMethod(adapters, base, work.bitmap);
    if (!checkpoint()) return nullptr;
    const auto masks = env->NewFloatArray(0);
    if (!masks) return nullptr;
    const auto toneResult = applyValidated(env, work.bitmap, tone, masks, nullptr, hasWarp);
    env->DeleteLocalRef(masks);
    if (!check(0, toneResult)) return nullptr;

    const auto transform = [&](jmethodID stage) {
        if (!checkpoint()) return false;
        const auto replacement = env->CallObjectMethod(adapters, stage, work.bitmap);
        if (env->ExceptionCheck() || !replacement) return false;
        work.replace(replacement);
        return !env->ExceptionCheck();
    };
    if (hasWarp && !transform(warp)) return nullptr;
    for (jsize index = 0; index < length; ++index) {
        if (!checkpoint()) return nullptr;
        const auto samples = static_cast<jfloatArray>(env->CallObjectMethod(adapters, lut, index));
        if (env->ExceptionCheck() || !samples) return nullptr;
        const auto result = applyBitmapLut(env, work.bitmap, sizes[index], samples, amounts[index]);
        env->DeleteLocalRef(samples);
        if (!check(1, result)) return nullptr;
    }
    if (hasWarp && sharpen > 0.01) {
        if (!checkpoint() || !check(2, sharpenBitmap(env, work.bitmap, sharpen))) return nullptr;
    }
    if (!checkpoint()) return nullptr;
    const auto view = renderCpuViewport(env, work.bitmap, viewportGeometry, viewportBounds, viewportHasAspect, adapters, current);
    if (env->ExceptionCheck() || !view) return nullptr;
    if (view != work.bitmap) work.replace(view);
    if (env->ExceptionCheck()) return nullptr;
    return checkpoint() ? work.finish() : nullptr;
}

namespace {
bool anchoredRow(JNIEnv *env, jobject rows, jmethodID method, int y, int width, std::vector<double> &coordinates) {
    auto array = static_cast<jdoubleArray>(env->CallObjectMethod(rows, method, y));
    if (env->ExceptionCheck())
        return false;
    if (!array)
        return false;
    if (env->GetArrayLength(array) != width * 2) {
        env->DeleteLocalRef(array);
        return false;
    }
    env->GetDoubleArrayRegion(array, 0, width * 2, coordinates.data());
    env->DeleteLocalRef(array);
    if (env->ExceptionCheck())
        return false;
    for (double v : coordinates)
        if (!std::isfinite(v) || std::abs(v) > 32769)
            return false;
    return true;
}
jmethodID rowMethod(JNIEnv *env, jobject rows) {
    if (!rows)
        return nullptr;
    jclass type = env->GetObjectClass(rows);
    if (!type)
        return nullptr;
    jmethodID method = env->GetMethodID(type, "row", "(I)[D");
    env->DeleteLocalRef(type);
    return method;
}
}
extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeAnchoredLocal(JNIEnv *env, jclass, jobject bitmap, jfloatArray parameters, jbyteArray weights, jobject rows) {
    if (!parameters || !weights)
        return -1;
    const int length = env->GetArrayLength(parameters), count = length / 14;
    if (length % 14 || count > 8 || env->GetArrayLength(weights) != count * 65536)
        return -1;
    AndroidBitmapInfo info{};
    if (!matchBitmapInfo(env, bitmap, info) || info.width > 32768 || info.height > 32768)
        return -3;
    jmethodID method = rowMethod(env, rows);
    if (!method)
        return -1;
    try {
        std::vector<float> data(length);
        env->GetFloatArrayRegion(parameters, 0, length, data.data());
        if (env->ExceptionCheck())
            return -1;
        const float lo[14] = {0, 0, 0, .0001f, .0001f, 0, -180, 0, -2, -100, -100, -100, -100, -100};
        const float hi[14] = {3, 1, 1, 1, 1, .99f, 180, 1, 2, 100, 100, 100, 100, 100};
        for (int i = 0; i < length; i++)
            if (!std::isfinite(data[i]) || data[i] < lo[i % 14] || data[i] > hi[i % 14] || (i % 14 == 0 && data[i] != std::floor(data[i])))
                return -2;
        std::vector<pb::Mask> masks(count);
        for (int i = 0; i < count; i++) {
            const float *a = data.data() + i * 14;
            auto &m = masks[i];
            m.type = int(a[0]);
            m.cx = a[1];
            m.cy = a[2];
            m.rx = a[3];
            m.ry = a[4];
            m.feather = a[5];
            m.angle = a[6];
            m.amount = a[7];
            m.exposure = a[8];
            m.temperature = a[9];
            m.tint = a[10];
            m.saturation = a[11];
            m.highlights = a[12];
            m.shadows = a[13];
            if (m.type == 3) {
                m.brush.resize(65536);
                env->GetByteArrayRegion(weights, i * 65536, 65536, reinterpret_cast<jbyte *>(m.brush.data()));
            }
        }
        if (env->ExceptionCheck())
            return -1;
        std::vector<double> points(info.width * 2);
        void *pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            return -5;
        if (!pixels) {
            AndroidBitmap_unlockPixels(env, bitmap);
            return -5;
        }
        PixelLease lease(env, bitmap, pixels, info);
        for (unsigned y = 0; y < info.height; y++) {
            if (!anchoredRow(env, rows, method, y, info.width, points))
                return -6;
            for (unsigned x = 0; x < info.width; x++) {
                const auto index = size_t(y) * info.width + x;
                const uint32_t v = lease.pixels[index];
                float color[3] = {float((v >> 16) & 255) / 255, float((v >> 8) & 255) / 255, float(v & 255) / 255};
                for (const auto &m : masks) {
                    if (!pb::maskActive(m))
                        continue;
                    const double u = points[x * 2], t = points[x * 2 + 1];
                    if (m.type == 3 && (u < 0 || t < 0 || u > 1 || t > 1))
                        continue;
                    const float weight = pb::maskWeight(m, float(u), float(t));
                    if (weight > .002f)
                        pb::applyMaskAdjust(color, m, weight * m.amount);
                }
                lease.pixels[index] = (v & 0xff000000u) | (uint32_t(std::lround(clamp01(color[0]) * 255)) << 16) |
                                      (uint32_t(std::lround(clamp01(color[1]) * 255)) << 8) | uint32_t(std::lround(clamp01(color[2]) * 255));
            }
        }
        return 0;
    } catch (const std::bad_alloc &) {
        PB_LOGE("PBColor", "legacy color render out of memory");
        return -4;
    } catch (...) {
        PB_LOGE("PBColor", "legacy color render failed");
        return -6;
    }
}
extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativeColor_nativeAnchoredMatch(JNIEnv *env, jclass, jobject bitmap, jfloatArray samples, jdouble amount, jfloatArray mask, jint aw, jint ah, jint bw, jint bh, jobject rows) {
    if (!samples || !mask || env->GetArrayLength(samples) != 33 * 33 * 33 * 3 || !std::isfinite(amount) || amount < 0 || amount > 1.5 ||
        !((aw == 0 && ah == 0) || (aw > 0 && aw <= 512 && ah > 0 && ah <= 512)) || env->GetArrayLength(mask) != aw * ah || bw < 1 || bh < 1 || bw > 32768 || bh > 32768)
        return -1;
    AndroidBitmapInfo info{};
    if (!matchBitmapInfo(env, bitmap, info) || info.width > unsigned(bw) || info.height > unsigned(bh))
        return -3;
    jmethodID method = rowMethod(env, rows);
    if (!method)
        return -1;
    try {
        Cube cube;
        cube.n = 33;
        cube.data.resize(33 * 33 * 33 * 3);
        env->GetFloatArrayRegion(samples, 0, cube.data.size(), cube.data.data());
        std::vector<float> alpha(aw * ah);
        if (!alpha.empty())
            env->GetFloatArrayRegion(mask, 0, alpha.size(), alpha.data());
        if (env->ExceptionCheck())
            return -1;
        for (float v : cube.data)
            if (!std::isfinite(v) || v < 0 || v > 1)
                return -2;
        for (float v : alpha)
            if (!std::isfinite(v) || v < 0 || v > 1)
                return -2;
        std::vector<double> points(info.width * 2);
        void *pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            return -5;
        if (!pixels) {
            AndroidBitmap_unlockPixels(env, bitmap);
            return -5;
        }
        PixelLease lease(env, bitmap, pixels, info);
        for (unsigned y = 0; y < info.height; y++) {
            if (!anchoredRow(env, rows, method, y, info.width, points))
                return -6;
            for (unsigned x = 0; x < info.width; x++) {
                double strength = amount;
                if (!alpha.empty()) {
                    double fx = std::clamp(bw > 1 ? (points[x * 2] * bw - .5) / (bw - 1) : 0.0, 0.0, 1.0) * (aw - 1);
                    double fy = std::clamp(bh > 1 ? (points[x * 2 + 1] * bh - .5) / (bh - 1) : 0.0, 0.0, 1.0) * (ah - 1);
                    int ix = int(fx), iy = int(fy), jx = std::min(ix + 1, aw - 1), jy = std::min(iy + 1, ah - 1);
                    double tx = fx - ix, ty = fy - iy;
                    strength *= ((alpha[iy * aw + ix] * (1 - tx) + alpha[iy * aw + jx] * tx) * (1 - ty) + (alpha[jy * aw + ix] * (1 - tx) + alpha[jy * aw + jx] * tx) * ty);
                }
                const auto index = size_t(y) * info.width + x;
                const uint32_t v = lease.pixels[index];
                double c[3] = {double((v >> 16) & 255) / 255, double((v >> 8) & 255) / 255, double(v & 255) / 255}, mapped[3];
                cubeSample(cube, c[0], c[1], c[2], mapped);
                for (int k = 0; k < 3; k++)
                    c[k] = clampd(c[k] + (mapped[k] - c[k]) * strength, 0.0, 1.0);
                lease.pixels[index] = (v & 0xff000000u) | (uint32_t(std::lround(c[0] * 255)) << 16) | (uint32_t(std::lround(c[1] * 255)) << 8) | uint32_t(std::lround(c[2] * 255));
            }
        }
        return 0;
    } catch (const std::bad_alloc &) {
        PB_LOGE("PBColor", "legacy color render out of memory");
        return -4;
    } catch (...) {
        PB_LOGE("PBColor", "legacy color render failed");
        return -6;
    }
}

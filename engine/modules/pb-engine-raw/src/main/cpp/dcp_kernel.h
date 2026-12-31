#pragma once
#include <cmath>
#include <cstdint>
namespace photobridge_dcp {

constexpr int kEncN = 4096;
constexpr int kHeaderShorts = 4;
constexpr int kHeaderInts = 4;

inline float clamp01(float v) { return v < 0.f ? 0.f : (v > 1.f ? 1.f : v); }

struct Kernel {
    float pre[9];
    float post[9];
    float be;

    int hsH = 0, hsS = 0, hsV = 0;
    bool hsGamma = false;
    const float *hs = nullptr;

    int lkH = 0, lkS = 0, lkV = 0;
    bool lkGamma = false;
    const float *lk = nullptr;

    const float *curve = nullptr;
    float enc[kEncN];
    float dec[kEncN];

    void buildEnc() {
        for (int i = 0; i < kEncN; ++i) {
            const float c = float(i) / float(kEncN - 1);
            enc[i] = (c <= 0.0031308f) ? 12.92f * c
                                       : 1.055f * std::pow(c, 1.0f / 2.4f) - 0.055f;
            dec[i] = (c <= 0.04045f) ? c / 12.92f
                                     : std::pow((c + 0.055f) / 1.055f, 2.4f);
        }
    }

    inline float encode(float v) const {
        const float c = clamp01(v);
        int idx = int(c * float(kEncN - 1));
        if (idx < 0)
            idx = 0;
        if (idx > kEncN - 1)
            idx = kEncN - 1;
        return enc[idx];
    }

    inline float decode(float v) const {
        const float c = clamp01(v);
        int idx = int(c * float(kEncN - 1));
        if (idx < 0)
            idx = 0;
        if (idx > kEncN - 1)
            idx = kEncN - 1;
        return dec[idx];
    }
};

inline void rgbToHsv(float &h, float &s, float &v, float r, float g, float b) {
    const float mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
    const float mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
    const float d = mx - mn;
    v = mx;
    if (d < 1e-5f || mx <= 0.f) {
        h = 0.f;
        s = 0.f;
        return;
    }
    s = d / mx;
    float hh;
    if (mx == r)
        hh = (g - b) / d;
    else if (mx == g)
        hh = 2.f + (b - r) / d;
    else
        hh = 4.f + (r - g) / d;
    if (hh < 0.f)
        hh += 6.f;
    else if (hh >= 6.f)
        hh -= 6.f;
    h = hh;
}

inline void hsvToRgb(float &r, float &g, float &b, float hIn, float sIn, float vIn) {
    float h = hIn;
    if (h < 0.f)
        h += 6.f;
    else if (h >= 6.f)
        h -= 6.f;
    while (h < 0.f)
        h += 6.f;
    while (h >= 6.f)
        h -= 6.f;
    const float s = sIn < 0.f ? 0.f : (sIn > 1.f ? 1.f : sIn);
    const float v = vIn;
    const int sector = int(h);
    const float f = h - float(sector);
    const float p = v * (1.f - s);
    const float q = v * (1.f - f * s);
    const float t = v * (1.f - (1.f - f) * s);
    switch (sector) {
    case 1:
        r = q;
        g = v;
        b = p;
        break;
    case 2:
        r = p;
        g = v;
        b = t;
        break;
    case 3:
        r = p;
        g = q;
        b = v;
        break;
    case 4:
        r = t;
        g = p;
        b = v;
        break;
    case 5:
        r = v;
        g = p;
        b = q;
        break;
    default:
        r = v;
        g = t;
        b = p;
        break;
    }
}

inline float encodeSrgbF(float c0) {
    const float c = clamp01(c0);
    return (c <= 0.0031308f) ? 12.92f * c : 1.055f * std::pow(c, 1.f / 2.4f) - 0.055f;
}

inline float decodeSrgbF(float c0) {
    const float c = clamp01(c0);
    return (c <= 0.04045f) ? c / 12.92f : std::pow((c + 0.055f) / 1.055f, 2.4f);
}

inline void applyHsd(const Kernel &k, bool useLook, float &r, float &g, float &b) {
    const int hueDiv = useLook ? k.lkH : k.hsH;
    const int satDiv = useLook ? k.lkS : k.hsS;
    const int valDiv = useLook ? k.lkV : k.hsV;
    const float *table = useLook ? k.lk : k.hs;
    const bool gamma = useLook ? k.lkGamma : k.hsGamma;
    if (hueDiv < 2 || satDiv < 2 || valDiv < 1 || table == nullptr)
        return;

    if (useLook) {
        r = r < 0.f ? 0.f : r;
        g = g < 0.f ? 0.f : g;
        b = b < 0.f ? 0.f : b;
    } else if (r < 0.f || g < 0.f || b < 0.f) {
        return;
    }
    float h, s, v;
    rgbToHsv(h, s, v, r, g, b);
    const float hIn = h, sIn = s, vIn = v;

    const float hScale = float(hueDiv) / 6.f;
    const float sScale = float(satDiv - 1);
    const float vScale = float(valDiv - 1);
    const int maxHue = hueDiv - 1;
    const int maxSat = satDiv - 2;
    const int maxVal = (valDiv - 2) > 0 ? (valDiv - 2) : 0;
    const int hueStep = satDiv;
    const int valStep = hueDiv * satDiv;

    float vEncoded = vIn;
    if (gamma)
        vEncoded = k.encode(vIn);

    const float hScaled = hIn * hScale;
    const float sScaled = clamp01(sIn) * sScale;
    int h0 = int(hScaled);
    if (h0 < 0)
        h0 = 0;
    const int s0 = int(sScaled) < 0 ? 0 : (int(sScaled) > maxSat ? maxSat : int(sScaled));
    int h1 = h0 + 1;
    if (h0 >= maxHue) {
        h0 = maxHue;
        h1 = 0;
    }
    const float hf1 = hScaled - float(h0);
    const float sf1 = sScaled - float(s0);
    const float hf0 = 1.f - hf1;
    const float sf0 = 1.f - sf1;

    float hueShift, satScale, valScale;

    if (valDiv < 2) {
        const int e00 = h0 * hueStep + s0;
        const int e01 = e00 + (h1 - h0) * hueStep;
        const float hs0 = hf0 * table[e00 * 3 + 0] + hf1 * table[e01 * 3 + 0];
        const float ss0 = hf0 * table[e00 * 3 + 1] + hf1 * table[e01 * 3 + 1];
        const float vs0 = hf0 * table[e00 * 3 + 2] + hf1 * table[e01 * 3 + 2];
        const float hs1 = hf0 * table[(e00 + 1) * 3 + 0] + hf1 * table[(e01 + 1) * 3 + 0];
        const float ss1 = hf0 * table[(e00 + 1) * 3 + 1] + hf1 * table[(e01 + 1) * 3 + 1];
        const float vs1 = hf0 * table[(e00 + 1) * 3 + 2] + hf1 * table[(e01 + 1) * 3 + 2];
        hueShift = sf0 * hs0 + sf1 * hs1;
        satScale = sf0 * ss0 + sf1 * ss1;
        valScale = sf0 * vs0 + sf1 * vs1;
    } else {
        const float vScaled = clamp01(vEncoded) * vScale;
        int v0 = int(vScaled);
        if (v0 < 0)
            v0 = 0;
        if (v0 > maxVal)
            v0 = maxVal;
        const int v1 = (v0 + 1) < (valDiv - 1) ? (v0 + 1) : (valDiv - 1);
        const float vf1 = vScaled - float(v0);
        const float vf0 = 1.f - vf1;

        const int e00 = v0 * valStep + h0 * hueStep + s0;
        const int e01 = e00 + (h1 - h0) * hueStep;
        const int e10 = e00 + (v1 - v0) * valStep;
        const int e11 = e01 + (v1 - v0) * valStep;

        auto interp = [&](int ch) -> float {
            const float c00 = hf0 * table[e00 * 3 + ch] + hf1 * table[e01 * 3 + ch];
            const float c10 = hf0 * table[e10 * 3 + ch] + hf1 * table[e11 * 3 + ch];
            const float c01 = hf0 * table[(e00 + 1) * 3 + ch] + hf1 * table[(e01 + 1) * 3 + ch];
            const float c11 = hf0 * table[(e10 + 1) * 3 + ch] + hf1 * table[(e11 + 1) * 3 + ch];
            const float c0 = vf0 * c00 + vf1 * c10;
            const float c1 = vf0 * c01 + vf1 * c11;
            return sf0 * c0 + sf1 * c1;
        };
        hueShift = interp(0);
        satScale = interp(1);
        valScale = interp(2);
    }

    hueShift *= 6.f / 360.f;
    float hOut = hIn + hueShift;
    hOut = std::fmod(std::fmod(hOut, 6.f) + 6.f, 6.f);
    const float sOut = (sIn * satScale) > 0.f ? (sIn * satScale) : 0.f;
    const float vOut = gamma ? k.decode(vEncoded * valScale) : vIn * valScale;
    hsvToRgb(r, g, b, hOut, sOut, vOut);
}

inline uint32_t shade(const Kernel &k, float r, float g, float b) {
    float p0 = k.pre[0] * r + k.pre[1] * g + k.pre[2] * b;
    float p1 = k.pre[3] * r + k.pre[4] * g + k.pre[5] * b;
    float p2 = k.pre[6] * r + k.pre[7] * g + k.pre[8] * b;

    if (k.hs != nullptr)
        applyHsd(k, false, p0, p1, p2);
    if (k.be != 1.f) {
        p0 *= k.be;
        p1 *= k.be;
        p2 *= k.be;
    }
    if (k.lk != nullptr)
        applyHsd(k, true, p0, p1, p2);
    if (k.curve != nullptr) {
        int i0 = int(clamp01(p0) * float(kEncN - 1));
        int i1 = int(clamp01(p1) * float(kEncN - 1));
        int i2 = int(clamp01(p2) * float(kEncN - 1));
        p0 = k.curve[i0];
        p1 = k.curve[i1];
        p2 = k.curve[i2];
    }

    const float s0 = k.post[0] * p0 + k.post[1] * p1 + k.post[2] * p2;
    const float s1 = k.post[3] * p0 + k.post[4] * p1 + k.post[5] * p2;
    const float s2 = k.post[6] * p0 + k.post[7] * p1 + k.post[8] * p2;

    const int R = int(k.encode(s0) * 255.f + 0.5f);
    const int G = int(k.encode(s1) * 255.f + 0.5f);
    const int B = int(k.encode(s2) * 255.f + 0.5f);
    return 0xFF000000u | (uint32_t(R) << 16) | (uint32_t(G) << 8) | uint32_t(B);
}

}

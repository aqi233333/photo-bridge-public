#include "pb_common.h"

#include <cmath>

namespace pbstitch {
namespace detail {

namespace {

struct SrgbTables {
    std::array<float, 256> toLinear{};
    std::array<uint8_t, 4097> toSrgb{};

    SrgbTables() {
        for (int i = 0; i < 256; ++i) {
            const double c = i / 255.0;
            const double lin = c <= 0.04045 ? c / 12.92 : std::pow((c + 0.055) / 1.055, 2.4);
            toLinear[static_cast<size_t>(i)] = static_cast<float>(lin);
        }
        for (int i = 0; i <= 4096; ++i) {
            const double c = i / 4096.0;
            const double s = c <= 0.0031308 ? c * 12.92 : 1.055 * std::pow(c, 1.0 / 2.4) - 0.055;
            toSrgb[static_cast<size_t>(i)] = static_cast<uint8_t>(clampi(static_cast<int>(std::lround(s * 255.0)), 0, 255));
        }
    }
};

const SrgbTables& tables() {
    static const SrgbTables instance;
    return instance;
}

}

float srgbToLinear8(int v) {
    return tables().toLinear[static_cast<size_t>(clampi(v, 0, 255))];
}

uint8_t linearToSrgb8(float v) {
    const float c = clampf(v, 0.0f, 1.0f);
    const int index = static_cast<int>(std::lround(static_cast<double>(c) * 4096.0));
    return tables().toSrgb[static_cast<size_t>(clampi(index, 0, 4096))];
}

uint32_t packArgb(uint8_t a, uint8_t r, uint8_t g, uint8_t b) {
    return (static_cast<uint32_t>(a) << 24) | (static_cast<uint32_t>(r) << 16) |
           (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(b);
}

void unpackArgb(uint32_t p, uint8_t* a, uint8_t* r, uint8_t* g, uint8_t* b) {
    *a = static_cast<uint8_t>((p >> 24) & 0xFF);
    *r = static_cast<uint8_t>((p >> 16) & 0xFF);
    *g = static_cast<uint8_t>((p >> 8) & 0xFF);
    *b = static_cast<uint8_t>(p & 0xFF);
}

float luma(uint32_t p) {
    const float r = static_cast<float>((p >> 16) & 0xFF);
    const float g = static_cast<float>((p >> 8) & 0xFF);
    const float b = static_cast<float>(p & 0xFF);
    return 0.2126f * r + 0.7152f * g + 0.0722f * b;
}

GrayImage toGray(const ArgbImage& image) {
    GrayImage out(image.width, image.height);
    for (size_t i = 0; i < image.argb.size(); ++i) out.v[i] = luma(image.argb[i]);
    return out;
}

LinearRgbaImage toLinear(const ArgbImage& image) {
    LinearRgbaImage out;
    out.w = image.width;
    out.h = image.height;
    out.v.resize(image.argb.size() * 4);
    for (size_t i = 0; i < image.argb.size(); ++i) {
        uint8_t a = 0, r = 0, g = 0, b = 0;
        unpackArgb(image.argb[i], &a, &r, &g, &b);
        const size_t o = i * 4;
        out.v[o + 0] = srgbToLinear8(r);
        out.v[o + 1] = srgbToLinear8(g);
        out.v[o + 2] = srgbToLinear8(b);
        out.v[o + 3] = a / 255.0f;
    }
    return out;
}

std::vector<GrayImage> buildPyramid(const GrayImage& base, int levels) {
    std::vector<GrayImage> pyramid;
    pyramid.push_back(base);
    for (int level = 1; level < levels; ++level) {
        const GrayImage& src = pyramid.back();
        if (src.w < 64 || src.h < 64) break;
        const int w = src.w / 2;
        const int h = src.h / 2;
        if (w < 32 || h < 32) break;
        GrayImage dst(w, h);
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                const int sx = x * 2;
                const int sy = y * 2;
                dst.at(x, y) = 0.25f * (src.at(sx, sy) + src.at(sx + 1, sy) + src.at(sx, sy + 1) + src.at(sx + 1, sy + 1));
            }
        }
        pyramid.push_back(std::move(dst));
    }
    return pyramid;
}

GrayImage blur3x3(const GrayImage& src) {
    GrayImage tmp(src.w, src.h);
    for (int y = 0; y < src.h; ++y) {
        for (int x = 0; x < src.w; ++x) {
            const float l = src.at(std::max(0, x - 1), y);
            const float c = src.at(x, y);
            const float r = src.at(std::min(src.w - 1, x + 1), y);
            tmp.at(x, y) = (l + 2.0f * c + r) * 0.25f;
        }
    }
    GrayImage out(src.w, src.h);
    for (int y = 0; y < src.h; ++y) {
        const int up = std::max(0, y - 1);
        const int down = std::min(src.h - 1, y + 1);
        for (int x = 0; x < src.w; ++x) {
            out.at(x, y) = (tmp.at(x, up) + 2.0f * tmp.at(x, y) + tmp.at(x, down)) * 0.25f;
        }
    }
    return out;
}

double bilinearGray(const GrayImage& image, double x, double y, bool* inside) {
    const double maxX = image.w - 1.0;
    const double maxY = image.h - 1.0;
    if (inside) *inside = x >= 0.0 && y >= 0.0 && x <= maxX && y <= maxY;
    if (x < -0.5 || y < -0.5 || x > maxX + 0.5 || y > maxY + 0.5) return 0.0;
    const double cx = clampd(x, 0.0, maxX);
    const double cy = clampd(y, 0.0, maxY);
    const int x0 = static_cast<int>(std::floor(cx));
    const int y0 = static_cast<int>(std::floor(cy));
    const int x1 = std::min(x0 + 1, image.w - 1);
    const int y1 = std::min(y0 + 1, image.h - 1);
    const double fx = cx - x0;
    const double fy = cy - y0;
    const double top = image.at(x0, y0) + (image.at(x1, y0) - image.at(x0, y0)) * fx;
    const double bottom = image.at(x0, y1) + (image.at(x1, y1) - image.at(x0, y1)) * fx;
    return top + (bottom - top) * fy;
}

bool bilinearLinear(const LinearRgbaImage& image, double x, double y, float out[4]) {
    const double maxX = image.w - 1.0;
    const double maxY = image.h - 1.0;
    if (x < -0.5 || y < -0.5 || x > maxX + 0.5 || y > maxY + 0.5) return false;
    const double cx = clampd(x, 0.0, maxX);
    const double cy = clampd(y, 0.0, maxY);
    const int x0 = static_cast<int>(std::floor(cx));
    const int y0 = static_cast<int>(std::floor(cy));
    const int x1 = std::min(x0 + 1, image.w - 1);
    const int y1 = std::min(y0 + 1, image.h - 1);
    const float fx = static_cast<float>(cx - x0);
    const float fy = static_cast<float>(cy - y0);
    const size_t o00 = (static_cast<size_t>(y0) * image.w + x0) * 4;
    const size_t o10 = (static_cast<size_t>(y0) * image.w + x1) * 4;
    const size_t o01 = (static_cast<size_t>(y1) * image.w + x0) * 4;
    const size_t o11 = (static_cast<size_t>(y1) * image.w + x1) * 4;
    for (int ch = 0; ch < 4; ++ch) {
        const float top = image.v[o00 + ch] + (image.v[o10 + ch] - image.v[o00 + ch]) * fx;
        const float bottom = image.v[o01 + ch] + (image.v[o11 + ch] - image.v[o01 + ch]) * fx;
        out[ch] = top + (bottom - top) * fy;
    }
    return true;
}

double nccOverlap(const GrayImage& reference, const GrayImage& moving, const Affine& movingToReference, int step) {
    if (!movingToReference.invertible()) return -1.0;
    const Affine referenceToMoving = movingToReference.inverse();
    double sumA = 0.0;
    double sumB = 0.0;
    double sumAA = 0.0;
    double sumBB = 0.0;
    double sumAB = 0.0;
    int64_t n = 0;
    for (int y = 0; y < reference.h; y += step) {
        for (int x = 0; x < reference.w; x += step) {
            double mx = 0.0;
            double my = 0.0;
            referenceToMoving.map(x + 0.5, y + 0.5, &mx, &my);
            if (mx < 0.0 || my < 0.0 || mx > moving.w - 1.0 || my > moving.h - 1.0) continue;
            const double va = reference.at(x, y);
            const double vb = bilinearGray(moving, mx, my);
            sumA += va;
            sumB += vb;
            sumAA += va * va;
            sumBB += vb * vb;
            sumAB += va * vb;
            ++n;
        }
    }
    if (n < 256) return -1.0;
    const double meanA = sumA / n;
    const double meanB = sumB / n;
    const double varA = sumAA / n - meanA * meanA;
    const double varB = sumBB / n - meanB * meanB;
    const double cov = sumAB / n - meanA * meanB;
    const double denom = std::sqrt(std::max(varA, 1e-12) * std::max(varB, 1e-12));
    return clampd(cov / denom, -1.0, 1.0);
}

bool solveDense(int n, double* a, double* b, double* x) {
    if (n <= 0 || n > 6) return false;
    const int kMax = 6;
    double m[kMax][kMax + 1];
    for (int r = 0; r < n; ++r) {
        for (int c = 0; c < n; ++c) m[r][c] = a[r * n + c];
        m[r][n] = b[r];
    }
    for (int col = 0; col < n; ++col) {
        int pivot = col;
        double best = std::fabs(m[col][col]);
        for (int r = col + 1; r < n; ++r) {
            const double v = std::fabs(m[r][col]);
            if (v > best) {
                best = v;
                pivot = r;
            }
        }
        if (best < 1e-12) return false;
        if (pivot != col) {
            for (int c = col; c <= n; ++c) std::swap(m[col][c], m[pivot][c]);
        }
        const double inv = 1.0 / m[col][col];
        for (int c = col; c <= n; ++c) m[col][c] *= inv;
        for (int r = 0; r < n; ++r) {
            if (r == col) continue;
            const double f = m[r][col];
            if (f == 0.0) continue;
            for (int c = col; c <= n; ++c) m[r][c] -= f * m[col][c];
        }
    }
    for (int r = 0; r < n; ++r) x[r] = m[r][n];
    return true;
}

}

ArgbImage resizeArgb(const ArgbImage& src, int width, int height) {
    if (width <= 0 || height <= 0) throw std::runtime_error("STITCH_FRAME_INVALID");
    if (width == src.width && height == src.height) return src;
    if (src.width <= 0 || src.height <= 0 || src.argb.size() != static_cast<size_t>(src.width) * src.height) {
        throw std::runtime_error("STITCH_FRAME_INVALID");
    }
    ArgbImage out;
    out.width = width;
    out.height = height;
    out.argb.assign(static_cast<size_t>(width) * height, 0xFF000000u);
    const double sx = static_cast<double>(src.width) / width;
    const double sy = static_cast<double>(src.height) / height;
    if (sx >= 1.0 && sy >= 1.0) {
        for (int y = 0; y < height; ++y) {
            const double y0 = y * sy;
            const double y1 = std::min((y + 1) * sy, static_cast<double>(src.height));
            const int iy0 = static_cast<int>(std::floor(y0));
            const int iy1 = std::min(static_cast<int>(std::ceil(y1)), src.height);
            for (int x = 0; x < width; ++x) {
                const double x0 = x * sx;
                const double x1 = std::min((x + 1) * sx, static_cast<double>(src.width));
                const int ix0 = static_cast<int>(std::floor(x0));
                const int ix1 = std::min(static_cast<int>(std::ceil(x1)), src.width);
                double a = 0, r = 0, g = 0, b = 0, wsum = 0;
                for (int yy = iy0; yy < iy1; ++yy) {
                    const double wy = std::min(y1, yy + 1.0) - std::max(y0, static_cast<double>(yy));
                    if (wy <= 0.0) continue;
                    for (int xx = ix0; xx < ix1; ++xx) {
                        const double wx = std::min(x1, xx + 1.0) - std::max(x0, static_cast<double>(xx));
                        if (wx <= 0.0) continue;
                        const double wt = wx * wy;
                        uint8_t pa = 0, pr = 0, pg = 0, pb = 0;
                        detail::unpackArgb(src.argb[static_cast<size_t>(yy) * src.width + xx], &pa, &pr, &pg, &pb);
                        a += pa * wt;
                        r += pr * wt;
                        g += pg * wt;
                        b += pb * wt;
                        wsum += wt;
                    }
                }
                if (wsum > 1e-9) {
                    const auto to8 = [](double v) { return static_cast<uint8_t>(detail::clampi(static_cast<int>(std::lround(v)), 0, 255)); };
                    out.argb[static_cast<size_t>(y) * width + x] =
                        detail::packArgb(to8(a / wsum), to8(r / wsum), to8(g / wsum), to8(b / wsum));
                }
            }
        }
    } else {
        for (int y = 0; y < height; ++y) {
            const double fy = detail::clampd((y + 0.5) * src.height / height - 0.5, 0.0, src.height - 1.0);
            const int y0 = static_cast<int>(std::floor(fy));
            const int y1 = std::min(y0 + 1, src.height - 1);
            const double wy = fy - y0;
            for (int x = 0; x < width; ++x) {
                const double fx = detail::clampd((x + 0.5) * src.width / width - 0.5, 0.0, src.width - 1.0);
                const int x0 = static_cast<int>(std::floor(fx));
                const int x1 = std::min(x0 + 1, src.width - 1);
                const double wx = fx - x0;
                const uint32_t p00 = src.argb[static_cast<size_t>(y0) * src.width + x0];
                const uint32_t p10 = src.argb[static_cast<size_t>(y0) * src.width + x1];
                const uint32_t p01 = src.argb[static_cast<size_t>(y1) * src.width + x0];
                const uint32_t p11 = src.argb[static_cast<size_t>(y1) * src.width + x1];
                uint8_t channels[4] = {0, 0, 0, 0};
                for (int ch = 0; ch < 4; ++ch) {
                    const int shift = 24 - ch * 8;
                    const double c00 = (p00 >> shift) & 0xFF;
                    const double c10 = (p10 >> shift) & 0xFF;
                    const double c01 = (p01 >> shift) & 0xFF;
                    const double c11 = (p11 >> shift) & 0xFF;
                    const double top = c00 + (c10 - c00) * wx;
                    const double bottom = c01 + (c11 - c01) * wx;
                    channels[ch] = static_cast<uint8_t>(detail::clampi(static_cast<int>(std::lround(top + (bottom - top) * wy)), 0, 255));
                }
                out.argb[static_cast<size_t>(y) * width + x] = detail::packArgb(channels[0], channels[1], channels[2], channels[3]);
            }
        }
    }
    return out;
}

}

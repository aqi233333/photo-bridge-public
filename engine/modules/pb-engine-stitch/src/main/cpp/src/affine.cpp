#include "pb_common.h"

#include <cmath>

namespace pbstitch {

Affine Affine::identity() { return Affine{}; }

Affine Affine::translation(double dx, double dy) {
    Affine m;
    m.tx = dx;
    m.ty = dy;
    return m;
}

Affine Affine::rotation(double radians) {
    const double cs = std::cos(radians);
    const double sn = std::sin(radians);
    Affine m;
    m.a = cs;
    m.b = -sn;
    m.c = sn;
    m.d = cs;
    return m;
}

Affine Affine::scale(double sx, double sy) {
    Affine m;
    m.a = sx;
    m.d = sy;
    return m;
}

void Affine::map(double x, double y, double* outX, double* outY) const {
    *outX = a * x + b * y + tx;
    *outY = c * x + d * y + ty;
}

double Affine::determinant() const { return a * d - b * c; }

bool Affine::finite() const {
    return std::isfinite(a) && std::isfinite(b) && std::isfinite(tx) &&
           std::isfinite(c) && std::isfinite(d) && std::isfinite(ty);
}

bool Affine::invertible() const {
    if (!finite()) return false;
    const double det = determinant();
    return std::fabs(det) > 1e-9;
}

Affine Affine::inverse() const {
    const double det = determinant();
    if (!finite() || std::fabs(det) < 1e-9) throw std::runtime_error("STITCH_GEOMETRY_INVALID");
    const double inv = 1.0 / det;
    Affine m;
    m.a = d * inv;
    m.b = -b * inv;
    m.c = -c * inv;
    m.d = a * inv;
    m.tx = -(m.a * tx + m.b * ty);
    m.ty = -(m.c * tx + m.d * ty);
    return m;
}

Affine Affine::then(const Affine& next) const {
    Affine m;
    m.a = next.a * a + next.b * c;
    m.b = next.a * b + next.b * d;
    m.tx = next.a * tx + next.b * ty + next.tx;
    m.c = next.c * a + next.d * c;
    m.d = next.c * b + next.d * d;
    m.ty = next.c * tx + next.d * ty + next.ty;
    return m;
}

}

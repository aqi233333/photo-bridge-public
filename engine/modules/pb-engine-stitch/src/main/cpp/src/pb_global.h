#pragma once

#include "pb_align.h"

namespace pbstitch {
namespace detail {

struct Link : InlierPoints {
    int referenceIndex = 0;
    int movingIndex = 0;
};

void refineTransforms(std::vector<Affine>& transforms, const std::vector<Link>& links);

}
}

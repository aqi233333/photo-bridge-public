#pragma once

#include <optional>
#include <string>
#include <string_view>

namespace pbraw {

struct DcpReference {
    std::u16string versionId;
    std::u16string hash;
    std::u16string cameraModel;
    std::u16string sourceMake;
    std::u16string sourceModel;
    float mix = 0.f;
    bool historicalMix = false;
};

struct DevelopRecipe {
    double exposure = 0, red = 1, green = 1, blue = 1;
    bool lowLight = false;
    std::optional<DcpReference> profile;
};

DevelopRecipe parseRecipe(int schema, std::optional<std::u16string_view> node);
bool nonBlank(std::u16string_view text, size_t maxLength);
bool cameraMatches(const DcpReference& reference, std::u16string_view profileModel,
                   std::u16string_view make, std::u16string_view model);

}

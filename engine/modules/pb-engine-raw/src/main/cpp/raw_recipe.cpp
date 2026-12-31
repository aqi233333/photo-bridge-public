#include "raw_recipe.h"

#include <algorithm>
#include <array>
#include <charconv>
#include <cmath>
#include <initializer_list>
#include <stdexcept>
#include <system_error>
#include <utility>
#include <vector>

namespace pbraw {
namespace {

using Text = std::u16string_view;

[[noreturn]] void invalid(const char* reason = "Invalid RAW development recipe") {
    throw std::invalid_argument(reason);
}

void expect(bool pass, const char* reason = "Invalid RAW development recipe") {
    if (!pass) invalid(reason);
}

enum class Kind { Object, Array, String, Number, True, False, Null };

struct Value {
    Kind kind;
    std::u16string content;
    std::vector<std::u16string> keys;
    std::vector<Value> children;

    explicit Value(Kind type) : kind(type) {}

    const Value* find(Text key) const {
        const auto it = std::find(keys.begin(), keys.end(), key);
        return it == keys.end() ? nullptr : &children[it - keys.begin()];
    }

    const Value& get(Text key) const {
        const auto* found = find(key);
        if (!found) invalid("Required RAW recipe field is missing");
        return *found;
    }

    Text text() const {
        expect(kind == Kind::String, "Expected a RAW recipe string");
        return content;
    }

    double number() const {
        expect(kind == Kind::Number, "Expected a RAW recipe number");
        const std::string token(content.begin(), content.end());
        double output = 0;
        const auto result = std::from_chars(token.data(), token.data() + token.size(), output);
        if (result.ec == std::errc::result_out_of_range) {
            const auto exponent = token.find_first_of("eE");
            if (exponent != std::string::npos && token[exponent + 1] == '-') {
                return token.front() == '-' ? -0.0 : 0.0;
            }
        }
        expect(result.ec == std::errc{} && result.ptr == token.data() + token.size() && std::isfinite(output),
               "RAW recipe number is out of range");
        return output;
    }

    bool boolean() const {
        expect(kind == Kind::True || kind == Kind::False, "Expected a RAW recipe boolean");
        return kind == Kind::True;
    }

    void shape(std::initializer_list<Text> required, std::initializer_list<Text> optional = {}) const {
        expect(kind == Kind::Object, "Expected a RAW recipe object");
        for (auto key : required) (void)get(key);
        for (const auto& key : keys) {
            expect(std::find(required.begin(), required.end(), key) != required.end() ||
                   std::find(optional.begin(), optional.end(), key) != optional.end(),
                   "Unknown field in RAW recipe");
        }
    }
};

class Parser {
public:
    explicit Parser(Text input) : remaining_(input) {
        expect(input.size() <= 32768, "RAW recipe exceeds size limit");
    }

    Value parse() {
        auto node = value(0);
        spaces();
        expect(remaining_.empty(), "Trailing RAW recipe contents");
        return node;
    }

private:
    Text remaining_;
    size_t nodes_ = 0;

    static bool digit(char16_t c) { return c >= u'0' && c <= u'9'; }

    void spaces() {
        while (!remaining_.empty()) {
            const auto c = remaining_.front();
            if (c != u' ' && c != u'\t' && c != u'\r' && c != u'\n') break;
            remaining_.remove_prefix(1);
        }
    }

    bool take(char16_t c) {
        if (remaining_.empty() || remaining_.front() != c) return false;
        remaining_.remove_prefix(1);
        return true;
    }

    char16_t next() {
        expect(!remaining_.empty(), "Truncated RAW recipe");
        const auto c = remaining_.front();
        remaining_.remove_prefix(1);
        return c;
    }

    std::u16string string() {
        expect(take(u'"'), "Expected RAW recipe string");
        std::u16string text;
        while (true) {
            char16_t c = next();
            if (c == u'"') return text;
            expect(c >= 32, "Unescaped RAW recipe control character");
            if (c == u'\\') {
                c = next();
                switch (c) {
                    case u'"': case u'\\': case u'/': break;
                    case u'b': c = u'\b'; break;
                    case u'f': c = u'\f'; break;
                    case u'n': c = u'\n'; break;
                    case u'r': c = u'\r'; break;
                    case u't': c = u'\t'; break;
                    case u'u': {
                        c = 0;
                        for (int n = 0; n < 4; ++n) {
                            const auto hex = next();
                            int v = hex >= u'a' && hex <= u'f' ? 10 + hex - u'a' :
                                    hex >= u'A' && hex <= u'F' ? 10 + hex - u'A' :
                                    digit(hex) ? hex - u'0' : -1;
                            expect(v >= 0, "Invalid RAW recipe Unicode escape");
                            c = char16_t((c << 4) | v);
                        }
                        break;
                    }
                    default: invalid("Invalid RAW recipe string escape");
                }
            }
            text.push_back(c);
        }
    }

    void digits() {
        const auto before = remaining_.size();
        while (!remaining_.empty() && digit(remaining_.front())) remaining_.remove_prefix(1);
        expect(remaining_.size() < before, "Invalid RAW recipe number");
    }

    Value number() {
        const auto start = remaining_;
        take(u'-');
        if (!take(u'0')) digits();
        if (take(u'.')) digits();
        if (take(u'e') || take(u'E')) {
            if (!take(u'+')) take(u'-');
            digits();
        }
        const size_t n = start.size() - remaining_.size();
        expect(n <= 270, "RAW recipe number exceeds size limit");
        Value result(Kind::Number);
        result.content = start.substr(0, n);
        return result;
    }

    Value literal(Text token, Kind kind) {
        expect(remaining_.substr(0, token.size()) == token);
        remaining_.remove_prefix(token.size());
        return Value(kind);
    }

    Value value(int depth) {
        expect(depth < 12 && ++nodes_ <= 128, "RAW recipe is too complex");
        spaces();
        if (take(u'{')) {
            Value result(Kind::Object);
            spaces();
            if (take(u'}')) return result;
            do {
                spaces();
                auto key = string();
                expect(!result.find(key), "Duplicate RAW recipe key");
                spaces();
                expect(take(u':'));
                result.keys.emplace_back(std::move(key));
                result.children.emplace_back(value(depth + 1));
                spaces();
            } while (take(u','));
            expect(take(u'}'));
            return result;
        }
        if (take(u'[')) {
            Value result(Kind::Array);
            spaces();
            if (take(u']')) return result;
            do {
                result.children.emplace_back(value(depth + 1));
                spaces();
            } while (take(u','));
            expect(take(u']'));
            return result;
        }
        expect(!remaining_.empty());
        switch (remaining_.front()) {
            case u'"': {
                Value result(Kind::String);
                result.content = string();
                return result;
            }
            case u'n': return literal(u"null", Kind::Null);
            case u't': return literal(u"true", Kind::True);
            case u'f': return literal(u"false", Kind::False);
            default: return number();
        }
    }
};

std::u16string normalizeCamera(Text name) {
    std::u16string out;
    constexpr std::pair<char16_t, Text> expansions[] = {
        {0xdf, u"SS"}, {0x131, u"I"}, {0x149, u"N"}, {0x17f, u"S"}, {0x1f0, u"J"},
        {0x1e96, u"H"}, {0x1e97, u"T"}, {0x1e98, u"W"}, {0x1e99, u"Y"}, {0x1e9a, u"A"},
        {0xfb00, u"FF"}, {0xfb01, u"FI"}, {0xfb02, u"FL"}, {0xfb03, u"FFI"},
        {0xfb04, u"FFL"}, {0xfb05, u"ST"}, {0xfb06, u"ST"},
    };
    for (const auto c : name) {
        if ((c >= u'A' && c <= u'Z') || (c >= u'0' && c <= u'9')) out.push_back(c);
        else if (c >= u'a' && c <= u'z') out.push_back(c - u'a' + u'A');
        else {
            for (const auto& [letter, ascii] : expansions) {
                if (c == letter) {
                    out.append(ascii);
                    break;
                }
            }
        }
    }
    return out;
}

std::pair<double, double> locusUv(double t) {
    const bool low = t <= 4000;
    const double x = low ? -0.2661239e9 / (t*t*t) - 0.2343589e6 / (t*t) + 0.8776956e3 / t + 0.179910
                         : -3.0258469e9 / (t*t*t) + 2.1070379e6 / (t*t) + 0.2226347e3 / t + 0.240390;
    const double y = low ? -0.9549476*x*x*x - 1.37418593*x*x + 2.09137015*x - 0.16748867
                         :  3.0817580*x*x*x - 5.87338670*x*x + 3.75112997*x - 0.37001483;
    const double d = -2*x + 12*y + 3;
    return {4*x / d, 6*y / d};
}

void whiteBalance(const Value& wb, DevelopRecipe& result) {
    const auto mode = wb.get(u"mode").text();
    const auto& gains = wb.get(u"gains");
    expect(gains.kind == Kind::Array && gains.children.size() == 3, "Expected three RAW white balance gains");
    result.red = gains.children[0].number();
    result.green = gains.children[1].number();
    result.blue = gains.children[2].number();
    for (const double gain : {result.red, result.green, result.blue}) {
        expect(gain >= 0.2 && gain <= 40.0, "RAW white balance gain is out of range");
    }
    if (mode == u"CAMERA_RELATIVE_RGB_V1") {
        wb.shape({u"mode", u"gains"});
        return;
    }
    expect(mode == u"KELVIN_TINT_V1", "Unsupported RAW white balance mode");
    wb.shape({u"mode", u"gains", u"kelvin", u"tint", u"algorithm"}, {u"auto"});
    const double t = wb.get(u"kelvin").number();
    const double tint = wb.get(u"tint").number();
    expect(t >= 2000 && t <= 12000, "KELVIN_RANGE_INVALID");
    expect(tint >= -0.02 && tint <= 0.02, "KELVIN_TINT_INVALID");
    expect(wb.get(u"algorithm").text() == u"cie1931-2deg-planckian-daylight-normal-duv-v1", "KELVIN_ALGORITHM_UNSUPPORTED");
    if (const auto* automatic = wb.find(u"auto")) {
        automatic->shape({u"method", u"cct", u"reason"});
        expect(automatic->get(u"cct").number() == t, "AUTO_WB_KELVIN_MISMATCH");
        expect(automatic->get(u"method").text() == u"MCCAMY_1992_XYZ_V1", "AUTO_WB_METHOD_UNSUPPORTED");
        expect(automatic->get(u"reason").text() == u"NEUTRAL_XYZ_ESTIMATE", "AUTO_WB_REASON_UNSUPPORTED");
    }
    const auto [u0, v0] = locusUv(t);
    const auto [ua, va] = locusUv(std::max(t - 1, 2000.0));
    const auto [ub, vb] = locusUv(std::min(t + 1, 12000.0));
    const double du = ub - ua, dv = vb - va;
    const double len = std::hypot(du, dv);
    expect(len > 1e-12, "KELVIN_LOCUS_DEGENERATE");
    const double sign = du < 0 ? -1 : 1;
    const double u = u0 - dv / len * sign * tint;
    const double v = v0 + du / len * sign * tint;
    const double d = 2*u - 8*v + 4;
    const double x = 3*u / d, y = 2*v / d;
    const double X = x / y, Z = (1 - x - y) / y;
    const double r = 3.2404542*X - 1.5371385 - 0.4985314*Z;
    const double g = -0.9692660*X + 1.8760108 + 0.0415560*Z;
    const double b = 0.0556434*X - 0.2040259 + 1.0572252*Z;
    expect(r > 1e-9 && g > 1e-9 && b > 1e-9, "KELVIN_WHITE_UNREPRESENTABLE");
    expect(result.green == 1 && std::abs(std::clamp(g/r, 0.2, 40.0) - result.red) <= 1e-9 &&
           std::abs(std::clamp(g/b, 0.2, 40.0) - result.blue) <= 1e-9, "KELVIN_GAINS_NOT_FIXED");
}

bool hex(char16_t c) { return (c >= u'0' && c <= u'9') || (c >= u'a' && c <= u'f'); }

DcpReference readProfile(const Value& value) {
    value.shape({u"kind", u"versionId", u"hash", u"name", u"cameraModel", u"sourceMake", u"sourceModel", u"matrixMix", u"reason"},
                {u"modelKey", u"matrixMixReason"});
    expect(value.get(u"kind").text() == u"DCP_PHOTOBRIDGE_V1", "Unsupported RAW profile");
    DcpReference out;
    out.versionId = value.get(u"versionId").text();
    out.hash = value.get(u"hash").text();
    expect(out.versionId.size() == 36 && out.hash.size() == 64 &&
           std::all_of(out.hash.begin(), out.hash.end(), hex), "Invalid DCP asset reference");
    for (size_t i = 0; i < out.versionId.size(); ++i) {
        expect(i == 8 || i == 13 || i == 18 || i == 23 ? out.versionId[i] == u'-' : hex(out.versionId[i]),
               "Invalid DCP asset version");
    }
    out.cameraModel = value.get(u"cameraModel").text();
    out.sourceMake = value.get(u"sourceMake").text();
    out.sourceModel = value.get(u"sourceModel").text();
    for (auto name : {Text(out.cameraModel), Text(out.sourceMake), Text(out.sourceModel), value.get(u"name").text()}) {
        expect(nonBlank(name, 512), "Invalid DCP reference name");
    }
    const auto reason = value.get(u"reason").text();
    expect(reason == u"USER_EXACT_MODEL" || reason == u"BUILTIN_EXACT_MODEL" ||
           reason == u"AUTO_EXACT_MODEL_ADOBE_V1", "Unsupported DCP reference reason");
    const auto mix = value.get(u"matrixMix").number();
    expect(mix >= 0 && mix <= 1, "DCP matrix mix out of range");
    out.mix = float(mix);
    const auto* choice = value.find(u"matrixMixReason");
    const auto tag = choice ? choice->text() : u"FIXED_VALUE";
    out.historicalMix = tag == u"FIXED_VALUE";
    expect(out.historicalMix || tag == u"USER" || (tag == u"DEFAULT_FIRST" && mix == 0) ||
           (tag == u"DEFAULT_SECOND" && mix == 1), "Unsupported DCP matrix mix reason");
    if (const auto* key = value.find(u"modelKey")) {
        const auto maker = normalizeCamera(out.sourceMake);
        auto model = normalizeCamera(out.sourceModel);
        if (model.compare(0, maker.size(), maker) == 0) model.erase(0, maker.size());
        expect(key->text() == maker + u":" + model, "DCP model key does not match source");
    }
    return out;
}

}

bool nonBlank(Text text, size_t maxLength) {
    if (text.size() > maxLength) return false;
    return std::any_of(text.begin(), text.end(), [](char16_t c) {
        return !((c >= 9 && c <= 13) || (c >= 0x1c && c <= 0x20) ||
                 c == 0xa0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200a) ||
                 c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000);
    });
}

bool cameraMatches(const DcpReference& reference, Text profileModel, Text make, Text model) {
    if (make != reference.sourceMake || model != reference.sourceModel || profileModel != reference.cameraModel) {
        return false;
    }
    const auto key = normalizeCamera(model);
    const auto profile = normalizeCamera(profileModel);
    return !key.empty() && (profile == key || profile == normalizeCamera(make) + key);
}

DevelopRecipe parseRecipe(int schema, std::optional<Text> node) {
    expect(schema == 1, "Unsupported RAW recipe schema");
    DevelopRecipe out;
    if (!node) return out;
    const auto json = Parser(*node).parse();
    json.shape({u"schema", u"decoder", u"demosaic", u"whiteBalance", u"exposureEv", u"lowLight",
                u"profile", u"workingSpace", u"shoulder"});
    const auto& version = json.get(u"schema");
    expect(version.kind == Kind::Number && version.content == u"1", "Unsupported RAW develop schema");
    expect(json.get(u"decoder").text() == u"libraw-0.21.4", "Unsupported RAW decoder");
    expect(json.get(u"demosaic").text() == u"AHD_V1", "Unsupported RAW demosaic");
    expect(json.get(u"workingSpace").text() == u"StandardSrgb8", "Unsupported RAW working space");
    expect(json.get(u"shoulder").text() == u"PHOTOBRIDGE_KNEE075_V1", "Unsupported RAW shoulder");
    out.lowLight = json.get(u"lowLight").boolean();
    out.exposure = json.get(u"exposureEv").number();
    expect(out.exposure >= -3 && out.exposure <= 3, "RAW exposure is out of range");
    whiteBalance(json.get(u"whiteBalance"), out);
    const auto& profile = json.get(u"profile");
    if (profile.kind == Kind::Object) out.profile = readProfile(profile);
    else expect(profile.text() == u"LIBRAW_MATRIX_V1", "Unsupported RAW profile");
    return out;
}

}

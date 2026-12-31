#include "pb_gpu_composite.h"
#include "pb_common.h"
#include "pb_astro.h"
#include "pb_stack.h"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <condition_variable>
#include <future>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>

namespace pbstitch::detail {
namespace {

constexpr int kTileSize = 1024;
constexpr uint64_t kBudgetBytes = 256 * 1024 * 1024;
constexpr GLenum kAttachments[] = {GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1};

constexpr char kAccumulateVertex[] = R"GLSL(#version 300 es
layout(location = 0) in vec2 aUnit;
uniform mat3 uFrameToClip;
uniform vec2 uFrameSize;
out vec2 vSource;
void main() {
    vSource = aUnit * uFrameSize;
    vec3 clip = uFrameToClip * vec3(vSource, 1.0);
    gl_Position = vec4(clip.xy, 0.0, 1.0);
}
)GLSL";

constexpr char kAccumulateFragment[] = R"GLSL(#version 300 es
precision highp float;
in vec2 vSource;
uniform sampler2D uFrame;
uniform vec2 uFrameSize;
uniform vec2 uPatchOrigin;
uniform vec2 uPatchSize;
uniform float uFeatherPx;
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outGeom;
void main() {
    vec4 c = texture(uFrame, (vSource - uPatchOrigin) / uPatchSize);
    float edge = min(min(vSource.x, vSource.y), min(uFrameSize.x - vSource.x, uFrameSize.y - vSource.y));
    float t = clamp(edge / max(uFeatherPx, 1e-3), 0.0, 1.0);
    float geom = t * t * (3.0 - 2.0 * t);
    float weight = geom * c.a;
    outColor = vec4(c.rgb * weight, weight);
    outGeom = vec4(0.0, c.a * geom, 0.0, geom);
}
)GLSL";

constexpr char kStackFragment[] = R"GLSL(#version 300 es
precision highp float;
precision highp int;
in vec2 vSource;
uniform highp sampler2D uFrame;
uniform highp sampler2D uReference;
uniform vec2 uFrameSize;
uniform vec2 uPatchOrigin;
uniform vec2 uPatchSize;
uniform float uFeatherPx;
uniform float uGain;
uniform float uBaseWeight;
uniform int uFusion;
uniform bool uIsReference;
uniform int uTileHeight;
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outGeom;

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float maxChannel(vec3 c) { return max(max(c.r, c.g), c.b); }
float at(vec2 p) { return luma(texture(uFrame, (p - uPatchOrigin) / uPatchSize).rgb); }

vec4 cubicWeights(float t) {
    float t2 = t * t;
    float t3 = t2 * t;
    return vec4(-0.5*t + t2 - 0.5*t3, 1.0 - 2.5*t2 + 1.5*t3,
                0.5*t + 2.0*t2 - 1.5*t3, -0.5*t2 + 0.5*t3);
}

vec3 sampleFocusRgb(vec2 p) {
    ivec2 upper = ivec2(uPatchSize) - 1;
    vec2 q = clamp(p - uPatchOrigin - 0.5, vec2(0), vec2(upper));
    ivec2 anchor = ivec2(q);
    vec4 wx = cubicWeights(fract(q.x));
    vec4 wy = cubicWeights(fract(q.y));
    vec3 sum = vec3(0), lo = vec3(1), hi = vec3(0);
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            vec3 color = texelFetch(uFrame, clamp(anchor + ivec2(x - 1, y - 1), ivec2(0), upper), 0).rgb;
            sum += color * wx[x] * wy[y];
            if (x >= 1 && x <= 2 && y >= 1 && y <= 2) {
                lo = min(lo, color);
                hi = max(hi, color);
            }
        }
    }
    return clamp(sum, lo, hi);
}

uniform highp sampler2D uFocus;
float focusWeight(vec2 p) {
    vec2 cell = p / 8.0 - floor(uPatchOrigin / 8.0);
    return texture(uFocus, cell / vec2(textureSize(uFocus, 0))).r;
}
void main() {
    vec4 c = texture(uFrame, (vSource - uPatchOrigin) / uPatchSize);
    float edge = min(min(vSource.x, vSource.y), min(uFrameSize.x - vSource.x, uFrameSize.y - vSource.y));
    if (edge <= 0.0) discard;
    if (uFusion == 2) {
        if (c.a <= 1e-3) discard;
        outColor = c;
        outGeom = vec4(0.0);
        return;
    }
    if (uFusion == 4 || uFusion == 5) {
        if (c.a <= 1e-3) discard;
        float blendWeight = 1.0;
        if (!uIsReference) {
            blendWeight = clamp(luma(c.rgb) / 0.04, 0.0, 1.0) *
                          clamp((1.0 - maxChannel(c.rgb)) / 0.10, 0.0, 1.0);
            c.rgb = clamp(c.rgb * uGain, 0.0, 1.0);
            ivec2 tile = ivec2(gl_FragCoord.xy);
            ivec2 p = ivec2(tile.x, uTileHeight - 1 - tile.y);
            vec4 reference = texelFetch(uReference, clamp(p, ivec2(0), textureSize(uReference, 0) - 1), 0);
            float baseline = luma(reference.rgb);
            if (reference.a > 0.75 && baseline > 0.015 && maxChannel(reference.rgb) < 0.95) {
                float limit = 0.045 + 0.18 * baseline;
                blendWeight *= clamp((2.0 * limit - abs(luma(c.rgb) - baseline)) / limit, 0.0, 1.0);
            }
        }
        if (blendWeight <= 1e-6) discard;
        if (uFusion == 4) {
            outColor = vec4(c.rgb * blendWeight, blendWeight * c.a);
        } else {
            outColor = vec4(mix(vec3(1.0), c.rgb, blendWeight), blendWeight * c.a);
        }
        outGeom = vec4(0.0);
        return;
    }

    float t = clamp(edge / max(uFeatherPx, 1e-3), 0.0, 1.0);
    float geometry = t * t * (3.0 - 2.0 * t);
    float weight = 1.0;
    if (uFusion == 1) {
        weight = clamp(luma(c.rgb) / 0.04, 0.0, 1.0) *
                 clamp((1.0 - maxChannel(c.rgb)) / 0.10, 0.0, 1.0);
        c.rgb *= uGain;
    }
    if (uFusion == 3) {
        weight = focusWeight(vSource);
    } else if (!uIsReference) {
        ivec2 tile = ivec2(gl_FragCoord.xy);
        ivec2 p = ivec2(tile.x, uTileHeight - 1 - tile.y);
        vec4 reference = texelFetch(uReference, clamp(p, ivec2(0), textureSize(uReference, 0) - 1), 0);
        float baseline = luma(reference.rgb);
        if (reference.a > 0.75 && baseline > 0.015 && maxChannel(reference.rgb) < 0.95) {
            float limit = 0.045 + 0.18 * baseline;
            weight *= clamp((2.0 * limit - abs(luma(c.rgb) - baseline)) / limit, 0.0, 1.0);
        }
    }
    geometry *= weight;
    if (uFusion == 1) geometry *= uBaseWeight;
    float colorWeight = geometry * c.a;
    if (colorWeight <= 1e-6) discard;
    if (uFusion == 3 && !uIsReference) c.rgb = sampleFocusRgb(vSource);
    outColor = vec4(c.rgb * colorWeight, colorWeight);
    outGeom = vec4(0.0, colorWeight, 0.0, geometry);
}
)GLSL";

constexpr char kFinalizeVertex[] = R"GLSL(#version 300 es
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
)GLSL";

constexpr char kFinalizeFragment[] = R"GLSL(#version 300 es
precision highp float;
uniform highp sampler2D uColor;
uniform highp sampler2D uGeom;
uniform vec3 uFillLinear;
uniform float uFillAlpha;
uniform highp sampler2D uReference;
uniform bool uRefCrop;
uniform bool uDirect;
uniform int uTileHeight;
out vec4 outColor;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 color = texelFetch(uColor, p, 0);
    vec4 geom = texelFetch(uGeom, p, 0);
    vec3 rgb;
    float alpha;
    if (uDirect && color.a > 1e-6) {
        rgb = color.rgb;
        alpha = color.a;
    } else if (color.a > 1e-6) {
        rgb = color.rgb / color.a;
        alpha = geom.a > 1e-6 ? geom.g / geom.a : 0.0;
    } else if (uRefCrop) {
        ivec2 q = ivec2(p.x, uTileHeight - 1 - p.y);
        vec4 reference = texelFetch(uReference, clamp(q, ivec2(0), textureSize(uReference, 0) - 1), 0);
        rgb = reference.rgb;
        alpha = reference.a;
    } else {
        rgb = uFillLinear;
        alpha = uFillAlpha;
    }
    outColor = vec4(rgb.b, rgb.g, rgb.r, alpha);
}
)GLSL";

constexpr char kAstroWarp[] = R"GLSL(#version 300 es
precision highp float;
uniform highp sampler2D uImage;
uniform vec2 uFrameSize;
uniform vec2 uOrigin;
uniform float uTileHeight;
uniform mat3 uInverse;
out vec4 color;
void main() {
    vec2 p = uOrigin + vec2(gl_FragCoord.x, uTileHeight - gl_FragCoord.y);
    vec2 q = (uInverse * vec3(p, 1.0)).xy;
    if (any(lessThan(q, vec2(0.0))) || any(greaterThanEqual(q, uFrameSize))) {
        color = vec4(0.0);
    } else {
        color = texture(uImage, q / uFrameSize);
    }
}
)GLSL";

constexpr char kAstroReduce[] = R"GLSL(#version 300 es
precision highp float;
precision highp int;
const int MAX_FRAMES = 64;
uniform highp sampler2DArray uLayers;
uniform int uReferenceLayer;
uniform int uFrames;
uniform int uBlend;
out vec4 color;

float median(inout float values[MAX_FRAMES], int n) {
    int mid = n / 2;
    int lo = 0, hi = n - 1;
    while (lo < hi) {
        float pivot = values[(lo + hi) / 2];
        int left = lo, right = hi, i = lo;
        while (i <= right) {
            float value = values[i];
            if (value < pivot) {
                values[i] = values[left];
                values[left++] = value;
                ++i;
            } else if (value > pivot) {
                values[i] = values[right];
                values[right--] = value;
            } else {
                ++i;
            }
        }
        if (mid < left) hi = left - 1;
        else if (mid > right) lo = right + 1;
        else break;
    }
    if ((n & 1) != 0) return values[mid];
    float lower = values[0];
    for (int i = 1; i < mid; ++i) lower = max(lower, values[i]);
    return 0.5 * (lower + values[mid]);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 frames[MAX_FRAMES];
    int count = 0;
    for (int i = 0; i < uFrames; ++i) {
        vec4 sampleColor = texelFetch(uLayers, ivec3(p, i), 0);
        if (sampleColor.a > 1e-3) frames[count++] = sampleColor;
    }
    if (count == 0) {
        color = texelFetch(uLayers, ivec3(p, uReferenceLayer), 0).bgra;
        return;
    }
    float scratch[MAX_FRAMES];
    if (uBlend == 1 || (uBlend == 2 && count < 3)) {
        vec4 result;
        for (int c = 0; c < 4; ++c) {
            for (int i = 0; i < count; ++i) scratch[i] = frames[i][c];
            result[c] = median(scratch, count);
        }
        color = result.bgra;
        return;
    }
    float lumas[MAX_FRAMES];
    float center = 0.0;
    float limit = 2.0;
    for (int i = 0; i < count; ++i) {
        lumas[i] = uBlend == 2 ? dot(frames[i].rgb, vec3(0.2126, 0.7152, 0.0722)) : 0.0;
        scratch[i] = lumas[i];
    }
    if (uBlend == 2) {
        center = median(scratch, count);
        for (int i = 0; i < count; ++i) scratch[i] = abs(lumas[i] - center);
        limit = max(0.006, 4.4478 * median(scratch, count));
    }

    vec3 accumulated = vec3(0.0);
    float weight = 0.0;
    int kept = 0;
    for (int pass = 0; pass < 3; ++pass) {
        accumulated = vec3(0.0);
        weight = 0.0;
        kept = 0;
        float sum = 0.0, squares = 0.0;
        for (int i = 0; i < count; ++i) {
            if (abs(lumas[i] - center) > limit) continue;
            vec4 c = frames[i];
            accumulated += c.rgb * c.a;
            weight += c.a;
            sum += lumas[i];
            squares += lumas[i] * lumas[i];
            ++kept;
        }
        if (uBlend != 2 || kept < 3 || pass == 2) break;
        center = sum / float(kept);
        float sigma = sqrt(max(0.0, squares / float(kept) - center * center));
        limit = min(limit, max(0.006, 3.0 * sigma));
    }
    color = weight > 0.0 ? vec4(accumulated.bgr / weight, weight / float(kept)) : vec4(0.0);
}
)GLSL";

class RenderContext {
public:
    RenderContext() = default;
    RenderContext(const RenderContext&) = delete;
    RenderContext& operator=(const RenderContext&) = delete;

    void initialize() {
        display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display_ == EGL_NO_DISPLAY || !eglInitialize(display_, nullptr, nullptr)) {
            throw GpuUnavailable("EGL initialization failed");
        }
        initialized_ = true;
        if (!eglBindAPI(EGL_OPENGL_ES_API)) {
            throw GpuUnavailable("EGL could not bind the OpenGL ES API");
        }

        const EGLint configAttributes[] = {
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
        };
        EGLConfig config = nullptr;
        EGLint count = 0;
        if (!eglChooseConfig(display_, configAttributes, &config, 1, &count) || count == 0) {
            throw GpuUnavailable("no EGL ES 3 pbuffer configuration");
        }
        const EGLint surfaceAttributes[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        surface_ = eglCreatePbufferSurface(display_, config, surfaceAttributes);
        const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context_ = eglCreateContext(display_, config, EGL_NO_CONTEXT, contextAttributes);
        if (surface_ == EGL_NO_SURFACE || context_ == EGL_NO_CONTEXT ||
            !eglMakeCurrent(display_, surface_, surface_, context_)) {
            throw GpuUnavailable("could not make the stitch EGL context current");
        }
        current_ = true;
    }

    ~RenderContext() {
        if (current_) eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
        if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
        if (initialized_) eglTerminate(display_);
        eglReleaseThread();
    }

private:
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLSurface surface_ = EGL_NO_SURFACE;
    EGLContext context_ = EGL_NO_CONTEXT;
    bool initialized_ = false;
    bool current_ = false;
};

void checkGl(const char* stage) {
    const GLenum error = glGetError();
    if (error != GL_NO_ERROR) {
        throw GpuUnavailable(std::string("GL error at ") + stage + ": " + std::to_string(error));
    }
}

void checkCancelled(const CancelFn& cancel) {
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
}

GLuint compile(GLenum type, const char* source) {
    const GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint success = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &success);
    if (success != GL_TRUE) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        throw GpuUnavailable(std::string("stitch shader compilation failed: ") + log);
    }
    return shader;
}

GLuint link(const char* vertexSource, const char* fragmentSource) {
    const GLuint vertex = compile(GL_VERTEX_SHADER, vertexSource);
    const GLuint fragment = compile(GL_FRAGMENT_SHADER, fragmentSource);
    const GLuint program = glCreateProgram();
    glAttachShader(program, vertex);
    glAttachShader(program, fragment);
    glLinkProgram(program);
    glDeleteShader(vertex);
    glDeleteShader(fragment);
    GLint success = GL_FALSE;
    glGetProgramiv(program, GL_LINK_STATUS, &success);
    if (success != GL_TRUE) {
        char log[512] = {};
        glGetProgramInfoLog(program, sizeof(log), nullptr, log);
        throw GpuUnavailable(std::string("stitch program link failed: ") + log);
    }
    return program;
}

bool supportsFloatColor() {
    GLint count = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &count);
    for (GLint i = 0; i < count; ++i) {
        const auto* extension = reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, i));
        if (extension && (std::string_view(extension) == "GL_EXT_color_buffer_half_float" ||
                          std::string_view(extension) == "GL_EXT_color_buffer_float")) return true;
    }
    return false;
}

GLuint texture(int width, int height, GLint format, GLenum type, GLint filter, const void* data = nullptr, GLuint id = 0) {
    if (!id) glGenTextures(1, &id);
    glBindTexture(GL_TEXTURE_2D, id);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, format, width, height, 0, format == GL_R16F ? GL_RED : GL_RGBA, type, data);
    checkGl("texture allocation");
    return id;
}

GLuint framebuffer(const GLuint* textures, int count) {
    GLuint id = 0;
    glGenFramebuffers(1, &id);
    glBindFramebuffer(GL_FRAMEBUFFER, id);
    for (int i = 0; i < count; ++i) {
        glFramebufferTexture2D(GL_FRAMEBUFFER, kAttachments[i], GL_TEXTURE_2D, textures[i], 0);
    }
    glDrawBuffers(count, kAttachments);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        throw GpuUnavailable("stitch framebuffer incomplete");
    }
    checkGl("framebuffer");
    return id;
}

struct AccumulatePass {
    GLuint program;
    GLint matrix;
    GLint size;
    GLint feather;
    GLint gain;
    GLint baseWeight;
    GLint isReference;
    GLint patchOrigin;
    GLint patchSize;

    AccumulatePass(bool stack, const StackFusion& fusion, int tileH)
        : program(link(kAccumulateVertex, stack ? kStackFragment : kAccumulateFragment)),
          matrix(glGetUniformLocation(program, "uFrameToClip")),
          size(glGetUniformLocation(program, "uFrameSize")),
          feather(glGetUniformLocation(program, "uFeatherPx")),
          gain(glGetUniformLocation(program, "uGain")),
          baseWeight(glGetUniformLocation(program, "uBaseWeight")),
          isReference(glGetUniformLocation(program, "uIsReference")),
          patchOrigin(glGetUniformLocation(program, "uPatchOrigin")),
          patchSize(glGetUniformLocation(program, "uPatchSize")) {
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "uFrame"), 0);
        glUniform1i(glGetUniformLocation(program, "uReference"), 2);
        glUniform1i(glGetUniformLocation(program, "uTileHeight"), tileH);
        const int mode = fusion.lighten ? 2 : fusion.screen ? 4 : fusion.multiply ? 5 :
                         fusion.focus ? 3 : fusion.normalizeExposure ? 1 : 0;
        glUniform1i(glGetUniformLocation(program, "uFusion"), mode);
    }

    void draw(GLuint frameTexture, const FrameRect& frame, const FrameRect& patch, const Affine& transform,
              double tx, double ty, double sx, double sy, const StitchConfig& config,
              float frameGain, float frameWeight, bool reference) const {
        glBindTexture(GL_TEXTURE_2D, frameTexture);
        const GLfloat frameToClip[] = {
            float(sx * transform.a), float(sy * transform.c), 0,
            float(sx * transform.b), float(sy * transform.d), 0,
            float(sx * tx - 1.0), float(sy * ty + 1.0), 1
        };
        glUniformMatrix3fv(matrix, 1, GL_FALSE, frameToClip);
        glUniform2f(size, frame.width, frame.height);
        glUniform2f(patchOrigin, patch.x, patch.y);
        glUniform2f(patchSize, patch.width, patch.height);
        glUniform1f(feather, std::max(config.featherMinPx,
                                    std::min(frame.width, frame.height) * config.featherFraction));
        glUniform1f(gain, frameGain);
        glUniform1f(baseWeight, frameWeight);
        glUniform1i(isReference, reference);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
};

struct FinalizePass {
    GLuint program = link(kFinalizeVertex, kFinalizeFragment);


    FinalizePass(uint32_t fill, bool stack, bool direct, int tileH) {
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "uColor"), 0);
        glUniform1i(glGetUniformLocation(program, "uGeom"), 1);
        glUniform1i(glGetUniformLocation(program, "uReference"), 2);
        glUniform1i(glGetUniformLocation(program, "uRefCrop"), stack);
        glUniform1i(glGetUniformLocation(program, "uDirect"), direct);
        glUniform1i(glGetUniformLocation(program, "uTileHeight"), tileH);
        glUniform3f(glGetUniformLocation(program, "uFillLinear"),
                    srgbToLinear8((fill >> 16) & 255), srgbToLinear8((fill >> 8) & 255),
                    srgbToLinear8(fill & 255));
        glUniform1f(glGetUniformLocation(program, "uFillAlpha"), (fill >> 24) / 255.0f);
    }

    void draw(const GLuint* accum) const {
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, accum[0]);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, accum[1]);
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }
};

class CallerCallbacks {
public:
    template <class Fn>
    auto invoke(Fn&& fn) {
        std::packaged_task<std::invoke_result_t<Fn>()> task(std::forward<Fn>(fn));
        auto result = task.get_future();
        {
            std::lock_guard lock(mutex_);
            request_ = [&task] { task(); };
        }
        changed_.notify_one();
        return result.get();
    }

    void finish() {
        {
            std::lock_guard lock(mutex_);
            finished_ = true;
        }
        changed_.notify_one();
    }

    void dispatchUntilFinished() {
        std::unique_lock lock(mutex_);
        while (!finished_) {
            changed_.wait(lock, [&] { return finished_ || request_; });
            if (request_) {
                auto request = std::exchange(request_, {});
                lock.unlock();
                request();
                lock.lock();
            }
        }
    }

private:
    std::mutex mutex_;
    std::condition_variable changed_;
    std::function<void()> request_;
    bool finished_ = false;
};

GLuint uploadFrame(const ArgbImage& frame, std::vector<uint32_t>& rgba, const CancelFn& cancel, GLuint reuse = 0) {
    checkCancelled(cancel);
    rgba.resize(frame.argb.size());
    for (int y = 0; y < frame.height; ++y) {
        if (y % 128 == 0) checkCancelled(cancel);
        const auto row = size_t(y) * frame.width;
        for (int x = 0; x < frame.width; ++x) {
            const uint32_t p = frame.argb[row + x];
            rgba[row + x] = (p & 0xff00ff00u) | ((p & 0xff0000u) >> 16) | ((p & 255u) << 16);
        }
    }
    return texture(frame.width, frame.height, GL_SRGB8_ALPHA8, GL_UNSIGNED_BYTE, GL_LINEAR, rgba.data(), reuse);
}

void outputTile(ArgbImage& output, const GpuTileSink& sink, const std::vector<uint32_t>& readback,
                int x, int y, int tileW, int tileH, const CancelFn& cancel) {
    const GpuTile tile{x, y, std::min(tileW, output.width - x), std::min(tileH, output.height - y),
                       -tileW, readback.data() + size_t(tileH - 1) * tileW};
    if (sink) {
        sink(tile, cancel);
        return;
    }
    for (int row = 0; row < tile.height; ++row) {
        std::copy_n(tile.firstRow + ptrdiff_t(row) * tile.stride, tile.width,
                    output.argb.data() + size_t(y + row) * output.width + x);
    }
}

ArgbImage renderAstroGpu(const FrameSource& frames, const std::vector<Affine>& transforms,
                         const CanvasPlan& canvas, const StitchConfig& config,
                         const ProgressFn& progress, const CancelFn& cancel, GLint maxTexture, const GpuTileSink& sink) {
    static_assert(kMaxAstroBatch == 64, "Keep kAstroReduce MAX_FRAMES synchronized");
    const auto active = astroInputs(frames, transforms, canvas);
    int tileW = std::min({256, canvas.width, maxTexture});
    int tileH = std::min({256, canvas.height, maxTexture});
    GLint maxLayers = 0;
    glGetIntegerv(GL_MAX_ARRAY_TEXTURE_LAYERS, &maxLayers);
    if (size_t(maxLayers) < active.size()) throw GpuUnavailable("astronomy texture array layer limit exceeded");
    std::vector<Affine> inverse;
    for (size_t i : active) inverse.push_back(transforms[i].inverse());
    const GLint reference = std::find(active.begin(), active.end(), size_t(canvas.referenceIndex)) - active.begin();
    const auto fits = [&] {
        const uint64_t bytes = uint64_t(tileW) * tileH * 8 * (active.size() + 1);
        for (size_t i = 0; i < active.size(); ++i) {
            const auto frame = frames.dimensions(active[i]);
            const auto& m = inverse[i];
            const auto w = std::min<double>(frame.width, std::abs(m.a) * tileW + std::abs(m.b) * tileH + 4);
            const auto h = std::min<double>(frame.height, std::abs(m.c) * tileW + std::abs(m.d) * tileH + 4);
            if (w > maxTexture || h > maxTexture || bytes + w * h * 4 > kBudgetBytes) return false;
        }
        return true;
    };
    while (!fits()) {
        if (tileW == 1 && tileH == 1) throw GpuUnavailable("astronomy source tile exceeds GPU budget");
        tileW = std::max(1, tileW / 2);
        tileH = std::max(1, tileH / 2);
    }

    GLuint layers = 0, aligned = 0;
    glGenTextures(1, &layers);
    glBindTexture(GL_TEXTURE_2D_ARRAY, layers);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexStorage3D(GL_TEXTURE_2D_ARRAY, 1, GL_RGBA16F, tileW, tileH, active.size());
    glGenFramebuffers(1, &aligned);
    glBindFramebuffer(GL_FRAMEBUFFER, aligned);
    glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, layers, 0, 0);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        throw GpuUnavailable("astronomy alignment framebuffer incomplete");
    }

    const GLuint outputTex = texture(tileW, tileH, GL_SRGB8_ALPHA8, GL_UNSIGNED_BYTE, GL_NEAREST);
    const GLuint outputFbo = framebuffer(&outputTex, 1);
    const GLuint warp = link(kFinalizeVertex, kAstroWarp);
    const GLuint combine = link(kFinalizeVertex, kAstroReduce);
    glUseProgram(warp);
    glUniform1i(glGetUniformLocation(warp, "uImage"), 0);
    glUniform1f(glGetUniformLocation(warp, "uTileHeight"), tileH);
    const GLint sourceSize = glGetUniformLocation(warp, "uFrameSize");
    const GLint transform = glGetUniformLocation(warp, "uInverse");
    const GLint warpOrigin = glGetUniformLocation(warp, "uOrigin");
    glUseProgram(combine);
    glUniform1i(glGetUniformLocation(combine, "uLayers"), 1);
    glUniform1i(glGetUniformLocation(combine, "uReferenceLayer"), reference);
    glUniform1i(glGetUniformLocation(combine, "uFrames"), active.size());
    glUniform1i(glGetUniformLocation(combine, "uBlend"), int(config.astroBlend));
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D_ARRAY, layers);
    glActiveTexture(GL_TEXTURE0);
    glViewport(0, 0, tileW, tileH);
    checkGl("astronomy GPU setup");

    ArgbImage output{canvas.width, canvas.height, {}};
    if (!sink) output.argb.resize(size_t(canvas.width) * canvas.height);
    std::vector<uint32_t> readback(size_t(tileW) * tileH);
    const int rows = 1 + (canvas.height - 1) / tileH;
    const int cols = 1 + (canvas.width - 1) / tileW;
    int64_t finished = 0;
    GLuint scratchTexture = 0;
    std::vector<uint32_t> upload;
    for (int row = 0; row < rows; ++row) {
        const int y = row * tileH;
        for (int col = 0; col < cols; ++col) {
            const int x = col * tileW;
            glBindFramebuffer(GL_FRAMEBUFFER, aligned);
            glUseProgram(warp);
            glUniform2f(warpOrigin, x, y);
            for (size_t i = 0; i < active.size(); ++i) {
                checkCancelled(cancel);
                const auto& m = inverse[i];
                const FrameRect tile{x, y, std::min(tileW, canvas.width - x), std::min(tileH, canvas.height - y)};
                const auto bounds = sourceTileBounds(m, tile, frames.dimensions(active[i]));
                glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, layers, 0, i);
                if (bounds.width == 0 || bounds.height == 0) {
                    constexpr GLfloat transparent[] = {0, 0, 0, 0};
                    glClearBufferfv(GL_COLOR, 0, transparent);
                    continue;
                }
                const auto patch = frames.region(active[i], bounds);
                scratchTexture = uploadFrame(patch, upload, cancel, scratchTexture);
                const GLfloat matrix[] = {float(m.a), float(m.c), 0, float(m.b), float(m.d), 0,
                                          float(m.tx - bounds.x), float(m.ty - bounds.y), 1};
                glUniform2f(sourceSize, bounds.width, bounds.height);
                glUniformMatrix3fv(transform, 1, GL_FALSE, matrix);
                glBindTexture(GL_TEXTURE_2D, scratchTexture);
                glDrawArrays(GL_TRIANGLES, 0, 3);
            }
            glBindFramebuffer(GL_FRAMEBUFFER, outputFbo);
            glUseProgram(combine);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glReadPixels(0, 0, tileW, tileH, GL_RGBA, GL_UNSIGNED_BYTE, readback.data());
            checkGl("astronomy reduction and readback");
            checkCancelled(cancel);
            outputTile(output, sink, readback, x, y, tileW, tileH, cancel);
            ++finished;
            if (progress) progress("gpu", double(finished) / (int64_t(rows) * cols));
        }
    }
    checkCancelled(cancel);
    return output;
}

GLint requireTileTextures() {
    GLint maxTexture = 0;
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &maxTexture);
    if (!supportsFloatColor() || maxTexture <= 0) {
        throw GpuUnavailable("RGBA16F render target is not supported");
    }
    return maxTexture;
}

ArgbImage renderRegions(const FrameRegionSource& source, const std::vector<Affine>& transforms,
                        const CanvasPlan& canvas, const StitchConfig& config, const StackFusion& fusion,
                        const ProgressFn& progress, const CancelFn& cancel, GLint maxTexture, const GpuTileSink& sink) {
    const bool stack = config.mode != StitchMode::Panorama;
    const int halo = fusion.focus ? 88 : 1;
    std::vector<Affine> inverse;
    inverse.reserve(transforms.size());
    for (auto transform : transforms) {
        transform.tx += canvas.offsetX;
        transform.ty += canvas.offsetY;
        inverse.push_back(transform.inverse());
    }
    int tileW = std::min({kTileSize, canvas.width, maxTexture});
    int tileH = std::min({kTileSize, canvas.height, maxTexture});
    const auto fits = [&] {
        for (size_t i = 0; i < inverse.size(); ++i) {
            const auto& m = inverse[i];
            const auto frame = source.dimensions(i);
            const auto w = std::min<double>(frame.width, std::abs(m.a) * tileW + std::abs(m.b) * tileH + 2 * halo + 2);
            const auto h = std::min<double>(frame.height, std::abs(m.c) * tileW + std::abs(m.d) * tileH + 2 * halo + 2);
            if (w > maxTexture || h > maxTexture ||
                w * h * 4 + uint64_t(tileW) * tileH * (stack ? 28 : 24) > kBudgetBytes) return false;
        }
        return true;
    };
    while (!fits()) {
        if (tileW == 1 && tileH == 1) throw GpuUnavailable("source region exceeds GPU budget");
        tileW = std::max(1, tileW / 2);
        tileH = std::max(1, tileH / 2);
    }

    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    GLuint sourceTexture = 0;
    GLuint focusTexture = 0;
    GLuint referenceTexture = 0;
    std::vector<uint32_t> upload;

    const GLuint accum[] = {
        texture(tileW, tileH, GL_RGBA16F, GL_HALF_FLOAT, GL_NEAREST),
        texture(tileW, tileH, GL_RGBA16F, GL_HALF_FLOAT, GL_NEAREST)
    };
    const GLuint accumFbo = framebuffer(accum, 2);
    const GLuint outputTex = texture(tileW, tileH, GL_SRGB8_ALPHA8, GL_UNSIGNED_BYTE, GL_NEAREST);
    const GLuint outputFbo = framebuffer(&outputTex, 1);
    const AccumulatePass accumulate(stack, fusion, tileH);
    if (fusion.focus) glUniform1i(glGetUniformLocation(accumulate.program, "uFocus"), 3);
    const bool direct = fusion.lighten || fusion.screen || fusion.multiply;
    const FinalizePass finalize(config.fillArgb, stack, direct, tileH);

    constexpr GLfloat vertices[] = {0, 0, 1, 0, 0, 1, 1, 1};
    GLuint vao = 0;
    GLuint buffer = 0;
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(1, &buffer);
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glBufferData(GL_ARRAY_BUFFER, sizeof(vertices), vertices, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
    glEnableVertexAttribArray(0);
    glViewport(0, 0, tileW, tileH);
    if (fusion.lighten) {
        glBlendEquation(GL_MAX);
        glBlendFunc(GL_ONE, GL_ONE);
        glClearColor(0, 0, 0, 0);
    } else if (fusion.screen) {
        glBlendEquation(GL_FUNC_ADD);
        glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_COLOR, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glClearColor(0, 0, 0, 0);
    } else if (fusion.multiply) {
        glBlendEquation(GL_FUNC_ADD);
        glBlendFuncSeparate(GL_DST_COLOR, GL_ZERO, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glClearColor(1, 1, 1, 0);
    } else {
        glBlendEquation(GL_FUNC_ADD);
        glBlendFunc(GL_ONE, GL_ONE);
        glClearColor(0, 0, 0, 0);
    }
    checkGl("stitch setup");

    ArgbImage output;
    output.width = canvas.width;
    output.height = canvas.height;
    if (!sink) output.argb.resize(size_t(canvas.width) * canvas.height);
    std::vector<uint32_t> readback(size_t(tileW) * tileH);
    const int columns = 1 + (canvas.width - 1) / tileW;
    const int rows = 1 + (canvas.height - 1) / tileH;
    const auto tileCount = int64_t(columns) * rows;
    int64_t done = 0;
    for (int row = 0; row < rows; ++row) {
        const int y = row * tileH;
        for (int col = 0; col < columns; ++col) {
            checkCancelled(cancel);
            const int x = col * tileW;
            glBindFramebuffer(GL_FRAMEBUFFER, accumFbo);
            glClear(GL_COLOR_BUFFER_BIT);
            glEnable(GL_BLEND);
            glUseProgram(accumulate.program);
            const FrameRect tile{x, y, std::min(tileW, canvas.width - x), std::min(tileH, canvas.height - y)};
            if (stack) {
                glActiveTexture(GL_TEXTURE2);
                const auto reference = source.region(canvas.referenceIndex, tile);
                referenceTexture = uploadFrame(reference, upload, cancel, referenceTexture);
            }
            glActiveTexture(GL_TEXTURE0);
            for (size_t i = 0; i < source.count(); ++i) {
                checkCancelled(cancel);
                const auto& transform = transforms[i];
                const auto dimensions = source.dimensions(i);
                const auto bounds = sourceTileBounds(inverse[i], tile, dimensions, halo);
                if (bounds.width == 0 || bounds.height == 0) continue;
                const auto patch = source.region(i, bounds);
                if (fusion.focus) {
                    const auto map = focusMap(patch, bounds.x, bounds.y, cancel);
                    glActiveTexture(GL_TEXTURE3);
                    focusTexture = texture(map.w, map.h, GL_R16F, GL_FLOAT, GL_LINEAR, map.v.data(), focusTexture);
                    glActiveTexture(GL_TEXTURE0);
                }
                sourceTexture = uploadFrame(patch, upload, cancel, sourceTexture);
                const bool referenceFrame = stack && i == size_t(canvas.referenceIndex);
                float baseWeight = 1.f;
                if (fusion.weighted) {
                    baseWeight = referenceFrame
                        ? 0.65f
                        : 0.35f / static_cast<float>(std::max<size_t>(1, source.count() - 1));
                }
                accumulate.draw(sourceTexture, dimensions, bounds, transform,
                                transform.tx + canvas.offsetX - x, transform.ty + canvas.offsetY - y,
                                2.0 / tileW, -2.0 / tileH, config,
                                stack ? fusion.gains[i] : 1.f, baseWeight, referenceFrame);
            }
            checkGl("accumulate");

            glBindFramebuffer(GL_FRAMEBUFFER, outputFbo);
            glDisable(GL_BLEND);
            finalize.draw(accum);
            glReadPixels(0, 0, tileW, tileH, GL_RGBA, GL_UNSIGNED_BYTE, readback.data());
            checkGl("finalize and readback");

            outputTile(output, sink, readback, x, y, tileW, tileH, cancel);
            ++done;
            if (progress) progress("gpu", 0.98 * double(done) / double(tileCount));
        }
    }
    checkCancelled(cancel);
    if (progress) progress("gpu", 1.0);
    checkCancelled(cancel);
    return output;
}

template <class Render>
ArgbImage runGpu(Render&& job, const ProgressFn& progress, const CancelFn& cancel) {
    CallerCallbacks caller;
    std::packaged_task<ArgbImage()> render([&] {
        ProgressFn report;
        CancelFn isCancelled;
        if (progress) {
            report = [&](const char* stage, double fraction) {
                caller.invoke([&] { progress(stage, fraction); });
            };
        }
        if (cancel) isCancelled = [&] { return caller.invoke(cancel); };
        return job(report, isCancelled);
    });
    auto result = render.get_future();
    std::thread worker;
    try {
        worker = std::thread([&] {
            render();
            caller.finish();
        });
    } catch (const std::system_error& error) {
        throw GpuUnavailable(error.what());
    }
    caller.dispatchUntilFinished();
    worker.join();
    return result.get();
}

}

ArgbImage compositeGpu(const std::vector<ArgbImage>& frames, const std::vector<Affine>& transforms,
                       const CanvasPlan& canvas, const StitchConfig& config,
                       const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink) {
    return runGpu([&](const ProgressFn& p, const CancelFn& c) {
        checkCancelled(c);
        RenderContext context;
        context.initialize();
        const auto maxTexture = requireTileTextures();
        const MemoryFrameSource source(frames);
        if (isAstro(config.mode)) return renderAstroGpu(source, transforms, canvas, config, p, c, maxTexture, sink);
        const auto fusion = prepareStackFusion(frames, transforms, canvas, config, c);
        return renderRegions(source, transforms, canvas, config, fusion, p, c, maxTexture, sink);
    }, progress, cancel);
}

ArgbImage compositeRegionsGpu(const FrameRegionSource& source, const std::vector<Affine>& transforms,
                              const CanvasPlan& canvas, const StitchConfig& config, const StackFusion& fusion,
                              const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink) {
    return runGpu([&](const ProgressFn& p, const CancelFn& c) {
        checkCancelled(c);
        RenderContext context;
        context.initialize();
        return renderRegions(source, transforms, canvas, config, fusion, p, c, requireTileTextures(), sink);
    }, progress, cancel);
}

ArgbImage compositeAstroGpu(const FrameSource& frames, const std::vector<Affine>& transforms,
                           const CanvasPlan& canvas, const StitchConfig& config,
                           const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink) {
    return runGpu([&](const ProgressFn& p, const CancelFn& c) {
        checkCancelled(c);
        RenderContext context;
        context.initialize();
        return renderAstroGpu(frames, transforms, canvas, config, p, c, requireTileTextures(), sink);
    }, progress, cancel);
}

}

#include <android/log.h>
#include <android/bitmap.h>
#include <android_native_app_glue.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <jni.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>
#include "xr_input.hpp"
#include "play_area_passthrough.hpp"
#include "pico_system_boundary.hpp"
#ifdef LI4WEI_ROOM_SCAN
#include "room_sensing.hpp"
#endif
#include "tracked_hands.hpp"
#include <deque>
#if defined(SIXTH_FACE_XR)
#include "director.h"
#elif defined(LI4WEI_MATERIAL_REVIEW)
#include "review_pass.h"
#endif

#define INFO(...) __android_log_print(ANDROID_LOG_INFO, "FourthwardXR", __VA_ARGS__)
#define ERROR(...) __android_log_print(ANDROID_LOG_ERROR, "FourthwardXR", __VA_ARGS__)

namespace {
void check(XrResult r, const char* operation) {
    if (XR_FAILED(r)) throw std::runtime_error(std::string(operation) + " failed: " + std::to_string(r));
}
#define XR_CHECK(call) check((call), #call)
using Matrix = std::array<float, 16>;
constexpr Matrix identity{1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
constexpr size_t stereoEyeCount = 2;
constexpr jsize uiQuadStride = 21;
using FrameClock = std::chrono::steady_clock;
constexpr size_t frameStatsInterval = 300;
struct FrameStats {
    FrameClock::time_point lastFrame{};
    std::array<float, frameStatsInterval> intervals{};
    std::array<float, frameStatsInterval> bridgeTimes{};
    size_t size = 0;

    void record(FrameClock::time_point submitted, float bridgeMs, XrDuration predictedPeriod) {
        if (lastFrame != FrameClock::time_point{}) {
            intervals[size] = std::chrono::duration<float, std::milli>(submitted - lastFrame).count();
            bridgeTimes[size] = bridgeMs;
            if (++size == intervals.size()) {
                float total = 0;
                for (float ms : intervals) total += ms;
                constexpr size_t p95 = frameStatsInterval * 95 / 100 - 1;
                std::nth_element(intervals.begin(), intervals.begin() + p95, intervals.end());
                std::nth_element(bridgeTimes.begin(), bridgeTimes.begin() + p95, bridgeTimes.end());
                INFO("Frame timing: app=%.1f fps intervalP95=%.2fms bridgeP95=%.2fms XRperiod=%.2fms",
                     1000.f * size / total, intervals[p95], bridgeTimes[p95], predictedPeriod * 1.e-6);
                size = 0;
            }
        }
        lastFrame = submitted;
    }

    void reset() {
        lastFrame = {};
        size = 0;
    }
};
Matrix multiply(const Matrix& a, const Matrix& b) {
    Matrix out{};
    for (int col = 0; col < 4; ++col) for (int row = 0; row < 4; ++row)
        for (int k = 0; k < 4; ++k) out[col * 4 + row] += a[k * 4 + row] * b[col * 4 + k];
    return out;
}
Matrix poseMatrix(const XrPosef& pose) {
    const auto q = pose.orientation;
    const float x = q.x, y = q.y, z = q.z, w = q.w;
    return {1-2*(y*y+z*z), 2*(x*y+z*w), 2*(x*z-y*w), 0,
            2*(x*y-z*w), 1-2*(x*x+z*z), 2*(y*z+x*w), 0,
            2*(x*z+y*w), 2*(y*z-x*w), 1-2*(x*x+y*y), 0,
            pose.position.x, pose.position.y, pose.position.z, 1};
}
Matrix inversePose(const XrPosef& pose) {
    const Matrix world = poseMatrix(pose);
    Matrix out{};
    for (int col = 0; col < 3; ++col) for (int row = 0; row < 3; ++row)
        out[col*4+row] = world[row*4+col];
    for (int row = 0; row < 3; ++row)
        out[12+row] = -(out[row]*pose.position.x + out[4+row]*pose.position.y + out[8+row]*pose.position.z);
    out[15] = 1;
    return out;
}
Matrix projection(const XrFovf& fov) {
    const float left = std::tan(fov.angleLeft), right = std::tan(fov.angleRight);
    const float down = std::tan(fov.angleDown), up = std::tan(fov.angleUp);
    constexpr float nearPlane = .03f, farPlane = 150.f;
    Matrix p{};
    p[0] = 2/(right-left); p[5] = 2/(up-down);
    p[8] = (right+left)/(right-left); p[9] = (up+down)/(up-down);
    p[10] = -(farPlane+nearPlane)/(farPlane-nearPlane); p[11] = -1;
    p[14] = -(2*farPlane*nearPlane)/(farPlane-nearPlane);
    return p;
}
GLuint compile(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr); glCompileShader(shader);
    GLint ok = 0; glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[2048]{}; glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        glDeleteShader(shader); throw std::runtime_error(log);
    }
    return shader;
}
GLuint program(const char* vertex, const char* fragment) {
    GLuint v = compile(GL_VERTEX_SHADER, vertex), f = 0, p = 0;
    try {
        f = compile(GL_FRAGMENT_SHADER, fragment); p = glCreateProgram();
        glAttachShader(p, v); glAttachShader(p, f); glLinkProgram(p);
        GLint ok = 0; glGetProgramiv(p, GL_LINK_STATUS, &ok);
        if (!ok) {
            char log[2048]{}; glGetProgramInfoLog(p, sizeof(log), nullptr, log);
            throw std::runtime_error(log);
        }
        glDeleteShader(v); glDeleteShader(f); return p;
    } catch (...) {
        glDeleteShader(v); if (f) glDeleteShader(f); if (p) glDeleteProgram(p); throw;
    }
}
const char* worldVertex = R"(#version 300 es
layout(location=0) in vec3 aPosition;
layout(location=1) in vec4 aColor;
uniform mat4 uMvp;
out vec4 vColor;
void main(){ gl_Position=uMvp*vec4(aPosition,1.0); vColor=aColor; }
)";
const char* worldFragment = R"(#version 300 es
precision highp float;
in vec4 vColor;
uniform bool uLinearize;
out vec4 outColor;
vec3 linear(vec3 c){return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),c));}
void main(){outColor=vec4(uLinearize?linear(vColor.rgb):vColor.rgb,vColor.a);}
)";
// The start exhibit shares the streaming VBO, with W in the otherwise unused opacity lane.
// Project the rotating solid into 3-space first; the two OpenXR cameras then see real stereo.
const char* exhibitVertex = R"(#version 300 es
layout(location=0) in vec3 aPosition;
layout(location=1) in vec4 aMaterial;
uniform mat4 uMvp;
uniform mat4 uProjection4;
uniform vec4 uCenterAndFocal;
out vec3 vPosition;
out vec3 vMaterial;
void main(){
    vec4 point = uProjection4 * vec4(aPosition, aMaterial.a);
    vPosition = uCenterAndFocal.xyz + point.xyz / (uCenterAndFocal.w - point.w);
    vMaterial = aMaterial.rgb;
    gl_Position = uMvp * vec4(vPosition, 1.0);
}
)";
const char* exhibitFragment = R"(#version 300 es
precision highp float;
in vec3 vPosition;
in vec3 vMaterial;
out vec4 outColor;
void main(){
    vec3 n = normalize(cross(dFdx(vPosition), dFdy(vPosition)));
    vec3 base = mix(vMaterial/12.92, pow((vMaterial+.055)/1.055, vec3(2.4)), step(vec3(.04045), vMaterial));
    float key = max(0.0, dot(n, normalize(vec3(-.52,.72,.56))));
    float fill = max(0.0, dot(n, normalize(vec3(.82,.15,-.45))));
    float glint = pow(max(0.0, dot(n, normalize(vec3(-.43,.56,.71)))), 28.0);
    vec3 lit = base * (.38 + .63*key) + vec3(.025,.035,.039)*fill + vec3(.12,.12,.105)*glint;
    outColor = vec4(lit,1.0);
}
)";
const char* uiVertex = R"(#version 300 es
layout(location=0) in mat4 aModel;
layout(location=4) in vec4 aUvRect;
layout(location=5) in float aOpacity;
uniform mat4 uViewProjection;
const vec2 corners[6] = vec2[6](
    vec2(0,0), vec2(0,1), vec2(1,1), vec2(0,0), vec2(1,1), vec2(1,0));
out vec2 vUv;
out vec2 vQuadPoint;
flat out float vOpacity;
flat out float vRingProgress;
flat out lowp int vHud;
void main() {
    vec2 corner = corners[gl_VertexID];
    vQuadPoint = vec2(corner.x - .5, .5 - corner.y);
    gl_Position = uViewProjection * (aModel * vec4(vQuadPoint, 0, 1));
    vUv = vec2(abs(corner.x == 0.0 ? aUvRect.x : aUvRect.z),
               corner.y == 0.0 ? aUvRect.y : aUvRect.w);
    vOpacity = aOpacity;
    // The model Z-axis does not move a quad: its position is always at local Z=0.
    vRingProgress = aModel[2].w - 1.0;
    vHud = aUvRect.x < 0.0 ? 1 : 0;
}
)";
const char* uiFragment = R"(#version 300 es
precision highp float;
in vec2 vUv;
in vec2 vQuadPoint;
flat in float vOpacity;
flat in float vRingProgress;
flat in lowp int vHud;
uniform sampler2D uTexture;
uniform sampler2D uHud;
uniform bool uLinearize;
out vec4 outColor;
vec3 linear(vec3 c){return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),c));}
float ringStroke(float distanceToArc, float aa) {
    const float halfWidth = .024;
    return 1.0 - smoothstep(halfWidth - aa * .5, halfWidth + aa * .5, distanceToArc);
}
float ringCoverage(vec2 point, float progress, float aa) {
    const float radius = .40;
    const float tau = 6.28318530718;
    float radiusDistance = abs(length(point) - radius);
    float track = ringStroke(radiusDistance, aa);
    if (track <= 0.0) return 0.0;
    // Palm-local coordinates start toward the fingers and sweep counterclockwise.
    float vertical = abs(point.y) < .000001 ? .000001 : point.y;
    float turn = fract(atan(-point.x, vertical) / tau);
    float arcDistance = radiusDistance;
    if (turn > progress) {
        float endAngle = progress * tau;
        vec2 start = vec2(0.0, radius);
        vec2 end = radius * vec2(-sin(endAngle), cos(endAngle));
        arcDistance = min(length(point - start), length(point - end));
    }
    return max(.22 * track, ringStroke(arcDistance, aa));
}
void main(){
    // Canvas has already antialiased the glyphs. Keep their original strokes at
    // reading distance, then blend down the mip chain as the panel gets smaller.
    // Compute gradients before selecting the sampler. Halving them keeps the original -1 LOD bias.
    vec2 dx = .5 * dFdx(vUv);
    vec2 dy = .5 * dFdy(vUv);
    vec2 quadDx = dFdx(vQuadPoint);
    vec2 quadDy = dFdy(vQuadPoint);
    vec4 c = vHud == 1 ? textureGrad(uHud, vUv, dx, dy) : textureGrad(uTexture, vUv, dx, dy);
    // Only the peripheral folded-room map requests a soft sample. Keep HUD type
    // and focused maps sharp. The negative W code reuses the otherwise idle model lane.
    if (vRingProgress < -1.0 && vHud == 0) {
        c = mix(c, textureLod(uTexture, vUv, 1.25), clamp(-vRingProgress - 1.0, 0.0, 1.0));
    }
    if (uLinearize && c.a > 0.0001) c.rgb = linear(c.rgb / c.a) * c.a;
    float coverage = 1.0;
    if (vRingProgress >= 0.0) {
        float aa = clamp(max(length(quadDx), length(quadDy)), .001, .065);
        coverage = ringCoverage(vQuadPoint, clamp(vRingProgress, 0.0, 1.0), aa);
    }
    outColor = c * (clamp(vOpacity, 0.0, 1.0) * coverage);
}
)";
const char* cinemaVertex = R"(#version 300 es
uniform mat4 uMvp;
uniform mat4 uUv;
const vec2 corners[4] = vec2[4](vec2(0,0), vec2(1,0), vec2(0,1), vec2(1,1));
out vec2 vUv;
void main(){
    vec2 corner = corners[gl_VertexID];
    gl_Position = uMvp * vec4(corner - .5, 0, 1);
    // SurfaceTexture supplies the crop and vertical flip for bottom-left-origin coordinates.
    vUv = (uUv * vec4(corner, 0, 1)).xy;
}
)";
const char* cinemaFragment = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform highp samplerExternalOES uMovie;
uniform float uOpacity;
out vec4 outColor;
void main(){
    vec3 c = clamp(texture(uMovie, vUv).rgb, 0.0, 1.0);
    vec3 linear = mix(c/12.92, pow((c+.055)/1.055, vec3(2.4)), step(vec3(.04045), c));
    outColor = vec4(linear, 1.0) * uOpacity;
}
)";
const char* presentVertex = R"(#version 300 es
const vec2 corners[3] = vec2[3](vec2(-1,-1), vec2(3,-1), vec2(-1,3));
void main(){gl_Position=vec4(corners[gl_VertexID],0,1);}
)";
const char* presentFragment = R"(#version 300 es
precision highp float;
uniform highp sampler2D uResolvedEye;
out vec4 outColor;
void main(){outColor=texelFetch(uResolvedEye,ivec2(gl_FragCoord.xy),0);}
)";
const char* feedbackVertex = R"(#version 300 es
const vec2 corners[3] = vec2[3](vec2(-1,-1), vec2(3,-1), vec2(-1,3));
uniform vec4 uFovTangents;
out vec2 vRay;
void main() {
    vec2 corner = corners[gl_VertexID];
    vRay = mix(uFovTangents.xz, uFovTangents.yw, corner * .5 + .5);
    gl_Position = vec4(corner, 0, 1);
}
)";
const char* feedbackFragment = R"(#version 300 es
precision highp float;
in vec2 vRay;
uniform vec4 uTint;
uniform vec2 uPeripheralExtent;
uniform float uSceneFade;
out vec4 outColor;
void main() {
    if (uSceneFade > 0.0) {
        outColor = vec4(0.0, 0.0, 0.0, uSceneFade);
        return;
    }
    // Both eyes share this angular contour. The center and far corners stay clear.
    vec2 p = abs(vRay / uPeripheralExtent);
    float radius = pow(dot(pow(p, vec2(2.5)), vec2(1.0)), .4);
    float band = smoothstep(.87, .93, radius) * (1.0 - smoothstep(.93, .985, radius));
    float alpha = uTint.a * band;
    outColor = vec4(uTint.rgb * alpha, alpha);
}
)";
struct Swapchain {
    XrSwapchain handle = XR_NULL_HANDLE;
    int width = 0, height = 0;
    std::vector<XrSwapchainImageOpenGLESKHR> images;
    std::vector<GLuint> framebuffers;
};
enum class EyeResolve { Direct, RenderToTexture, Blit };
struct Cinema {
    GLuint shader = 0, texture = 0;
    GLint mvpUniform = -1, uvUniform = -1, opacityUniform = -1;
    Matrix model{}, uv{};
    float opacity = -1.f;
    bool ready = false;

    bool active() const { return opacity >= 0.f; }

    void create() {
        try {
            shader = program(cinemaVertex, cinemaFragment);
            mvpUniform = glGetUniformLocation(shader, "uMvp");
            uvUniform = glGetUniformLocation(shader, "uUv");
            opacityUniform = glGetUniformLocation(shader, "uOpacity");
            glUseProgram(shader);
            glUniform1i(glGetUniformLocation(shader, "uMovie"), 0);
            glUseProgram(0);
            glGenTextures(1, &texture);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
            const GLenum error = glGetError();
            if (!texture || error != GL_NO_ERROR)
                throw std::runtime_error("External texture creation failed: " + std::to_string(error));
        } catch (const std::exception& error) {
            INFO("Cinema unavailable: %s", error.what());
            close();
        }
    }

    void draw(const Matrix& viewProjection) const {
        glClearColor(0.f, 0.f, 0.f, opacity);
        glClear(GL_COLOR_BUFFER_BIT);
        if (!ready || opacity == 0.f) return;
        const Matrix mvp = multiply(viewProjection, model);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
        glBindVertexArray(0);
        glUseProgram(shader);
        glUniformMatrix4fv(mvpUniform, 1, GL_FALSE, mvp.data());
        glUniformMatrix4fv(uvUniform, 1, GL_FALSE, uv.data());
        glUniform1f(opacityUniform, opacity);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    void close() {
        if (texture) glDeleteTextures(1, &texture);
        if (shader) glDeleteProgram(shader);
        texture = shader = 0;
    }
};
class Game {
public:
    android_app* app;
    JNIEnv* env = nullptr;
    XrInstance instance = XR_NULL_HANDLE;
    XrSystemId system = XR_NULL_SYSTEM_ID;
    XrSession session = XR_NULL_HANDLE;
    XrSpace space = XR_NULL_HANDLE, headSpace = XR_NULL_HANDLE;
    XrSessionState state = XR_SESSION_STATE_UNKNOWN;
    bool running = false, quit = false, initialized = false;
    bool xrInputFocused = false;
    PlayAreaPassthrough passthrough;
    bool passthroughActive = false;
    bool alphaBlendSupported = false;
    Cinema cinema;
#if defined(SIXTH_FACE_XR)
    six::Director director;
    jfieldID reviewState = nullptr;
    std::array<float, 10> reviewValues{};
    // A Bluetooth keyboard can operate the same viewer without a paired controller.
    int keyboardMask = 0;
    static int32_t keyEvent(android_app* host, AInputEvent* inputEvent) {
        if (AInputEvent_getType(inputEvent) != AINPUT_EVENT_TYPE_KEY) return 0;
        int bit = 0;
        switch (AKeyEvent_getKeyCode(inputEvent)) {
            case AKEYCODE_A: bit = 128; break;
            case AKEYCODE_X: bit = 1; break;
            case AKEYCODE_SPACE: case AKEYCODE_MEDIA_PLAY_PAUSE: bit = 2; break;
            case AKEYCODE_DPAD_LEFT: bit = 8; break;
            case AKEYCODE_DPAD_RIGHT: bit = 4; break;
            case AKEYCODE_R: bit = 32; break;
            case AKEYCODE_COMMA: bit = 256; break;
            case AKEYCODE_PERIOD: bit = 512; break;
#ifdef SIXTH_INK
            case AKEYCODE_C: bit = 1024; break;
            case AKEYCODE_G: bit = 2048; break;
            case AKEYCODE_J: bit = 4096; break;
#endif
            default: return 0;
        }
        if (AKeyEvent_getAction(inputEvent) == AKEY_EVENT_ACTION_DOWN)
            static_cast<Game*>(host->userData)->keyboardMask |= bit;
        return 1;
    }
#elif defined(LI4WEI_MATERIAL_REVIEW)
    six::ReviewPass material;
    jmethodID reviewSurface = nullptr;
    std::array<float, 4> finishOrigin{};
    six::V finishEye{};
#endif
    jmethodID cinemaTextureMethod = nullptr;
    jfieldID cinemaOpacityField = nullptr, cinemaModelField = nullptr, cinemaUvField = nullptr;
    XrReferenceSpaceType trackingSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
    XrExtent2Df stageBounds{};
    PicoSystemBoundary systemBoundary;
#ifdef LI4WEI_ROOM_SCAN
    RoomSensing sensing;
    jmethodID roomRequestMethod=nullptr, roomDataMethod=nullptr;
#endif
    XrTime nextBoundaryCheck = 0;
    jmethodID boundaryChangedMethod = nullptr;
    std::deque<XrEventDataReferenceSpaceChangePending> spaceChanges;
    jmethodID spaceChangedMethod = nullptr;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLConfig config{};
    std::vector<XrView> views;
    std::vector<Swapchain> swapchains;
    GLuint eyeDepth = 0, msaaColor = 0, msaaFramebuffer = 0;
    GLuint resolvedEye = 0, resolveFramebuffer = 0, presentProgram = 0;
    PFNGLFRAMEBUFFERTEXTURE2DMULTISAMPLEEXTPROC attachMultisampleTexture = nullptr;
    PFNGLRENDERBUFFERSTORAGEMULTISAMPLEEXTPROC allocateTileStorage = nullptr;
    GLuint worldProgram = 0, uiProgram = 0, worldVao = 0, worldVbo = 0;
    GLuint referenceVao = 0, referenceVbo = 0;
    GLuint sandboxVao = 0, sandboxVbo = 0;
    GLuint uiVao = 0, uiVbo = 0, uiTexture = 0, hudTexture = 0;
    GLint worldMvpUniform = -1, uiViewProjection = -1;
    GLuint effectsVao = 0, effectsVbo = 0, exhibitProgram = 0;
    GLint exhibitMvp = -1, exhibitMatrix = -1, exhibitCenter = -1;
    std::array<float, 20> exhibitProjection{};
    bool drawingExhibit = false;
    bool lightEnvironment = true;
    bool pullGlow = false;
    float physicalWarning = 0.f;
    bool calibrationPreview = false;
    GLuint feedbackProgram = 0;
    GLint feedbackTint = -1, feedbackFov = -1, feedbackExtent = -1;
    GLint feedbackFade = -1;
    float sceneFade = 0.f;
    jfieldID sceneFadeField = nullptr;
    GLuint boundaryVao = 0, boundaryVbo = 0;
    GLsizei boundaryCount = 0;
    jfieldID boundaryField = nullptr;
    GLuint handsVao = 0, handsVbo = 0, handsEbo = 0;
    TrackedHandsMesh hands;
    uint64_t uploadedHandIndexLayout = 0;
    jfieldID showHandsField = nullptr;
    GLsizei worldCount = 0;
    GLsizei worldAnnotationFirst = 0, referenceCount = 0, referencePlaneFirst = 0;
    GLsizei effectsCount = 0;
    GLsizei sandboxCount = 0;
    struct AtlasSize { uint32_t width = 0, height = 0; };
    AtlasSize uiSize, hudSize;
    jfieldID bitmapYField = nullptr;
    std::vector<float> quads;
    enum InputArray { Head, LeftHand, RightHand, Controls, InputArrayCount };
    std::array<jfloatArray, InputArrayCount> inputArrays{};
    Matrix worldModel = identity;
    std::array<float, 3> worldGeometryOffset{};
    bool translatedWorldGeometry = false;
    jobject bridge = nullptr;
    jmethodID frameMethod = nullptr, focusMethod = nullptr;
    jfieldID controllerPulseField = nullptr;
    jfieldID verticesField = nullptr, bitmapField = nullptr, hudBitmapField = nullptr, quadsField = nullptr, effectsField = nullptr;
    jfieldID referenceVerticesField = nullptr, referencePlaneFirstField = nullptr, worldAnnotationFirstField = nullptr;
    jfieldID sandboxVerticesField = nullptr;
    jfieldID worldModelField = nullptr, exhibitProjectionField = nullptr, lightEnvironmentField = nullptr;
    jfieldID worldGeometryOffsetField = nullptr;
    jfieldID pullGlowField = nullptr, physicalWarningField = nullptr, calibrationPreviewField = nullptr;
    XrTime previousTime = 0;
    uint64_t frames = 0;
    FrameStats frameStats;
    uint64_t textureUploads = 0, hudUploads = 0, atlasPatches = 0;
    uint64_t worldUploads = 0, referenceUploads = 0;
    XrVector3f lastLoggedHead{999,999,999};
    XrGameInput input;
    jmethodID recycleBitmap = nullptr;
    explicit Game(android_app* value): app(value) {}

    void javaCheck(const char* where) {
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe(); env->ExceptionClear();
            throw std::runtime_error(std::string("Java bridge error: ")+where);
        }
    }
    void initJava() {
        if (app->activity->vm->AttachCurrentThread(&env, nullptr) != JNI_OK)
            throw std::runtime_error("AttachCurrentThread failed");
        jclass activityClass = env->GetObjectClass(app->activity->clazz);
        jmethodID getter = env->GetMethodID(activityClass, "getGameBridge", "()Lcom/fourthward/game/vr/VrGameBridge;");
        javaCheck("getGameBridge lookup");
        jobject local = env->CallObjectMethod(app->activity->clazz, getter); javaCheck("getGameBridge");
        bridge = env->NewGlobalRef(local); env->DeleteLocalRef(local); env->DeleteLocalRef(activityClass);
        jclass bridgeClass = env->GetObjectClass(bridge);
#ifdef LI4WEI_CAPTURE
        frameMethod = env->GetMethodID(bridgeClass, "frame", "(J[F[F[F[F)Lcom/fourthward/game/vr/VrRenderFrame;");
#else
        frameMethod = env->GetMethodID(bridgeClass, "frame", "(F[F[F[F[F)Lcom/fourthward/game/vr/VrRenderFrame;");
#endif
        focusMethod = env->GetMethodID(bridgeClass, "setXrFocused", "(Z)V");
        cinemaTextureMethod = env->GetMethodID(bridgeClass, "setCinemaTexture", "(I)V");
        spaceChangedMethod = env->GetMethodID(bridgeClass, "playAreaSpaceChanged", "([F)V");
        boundaryChangedMethod = env->GetMethodID(bridgeClass, "systemBoundaryChanged", "([F)V");
#ifdef LI4WEI_ROOM_SCAN
        roomRequestMethod=env->GetMethodID(bridgeClass,"roomScanRequest","(I)I");
        roomDataMethod=env->GetMethodID(bridgeClass,"roomGeometry","(II[F[I[I)V");
#endif
#if defined(SIXTH_FACE_XR)
        reviewState = env->GetFieldID(bridgeClass, "reviewState", "[F");
#elif defined(LI4WEI_MATERIAL_REVIEW)
        reviewSurface = env->GetMethodID(bridgeClass, "reviewSurface", "()[F");
#endif
        javaCheck("frame lookup"); env->DeleteLocalRef(bridgeClass);
    }
    void initEgl() {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr))
            throw std::runtime_error("eglInitialize failed");
        eglBindAPI(EGL_OPENGL_ES_API);
        const EGLint attributes[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 0, EGL_NONE};
        EGLint count = 0;
        if (!eglChooseConfig(display, attributes, &config, 1, &count) || count == 0)
            throw std::runtime_error("No GLES3 EGL config");
        const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttributes);
        const EGLint surfaceAttributes[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        surface = eglCreatePbufferSurface(display, config, surfaceAttributes);
        if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE || !eglMakeCurrent(display, surface, surface, context))
            throw std::runtime_error("GLES3 context creation failed");
        INFO("GL=%s renderer=%s", glGetString(GL_VERSION), glGetString(GL_RENDERER));
    }
    void initialize() {
        initJava();
        PFN_xrInitializeLoaderKHR initializeLoader = nullptr;
        XR_CHECK(xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR", reinterpret_cast<PFN_xrVoidFunction*>(&initializeLoader)));
        XrLoaderInitInfoAndroidKHR loaderInfo{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
        loaderInfo.applicationVM = app->activity->vm; loaderInfo.applicationContext = app->activity->clazz;
        XR_CHECK(initializeLoader(reinterpret_cast<XrLoaderInitInfoBaseHeaderKHR*>(&loaderInfo)));
        uint32_t count = 0;
        XR_CHECK(xrEnumerateInstanceExtensionProperties(nullptr, 0, &count, nullptr));
        std::vector<XrExtensionProperties> available(count, {XR_TYPE_EXTENSION_PROPERTIES});
        XR_CHECK(xrEnumerateInstanceExtensionProperties(nullptr, count, &count, available.data()));
        auto supports = [&](const char* name) {
            return std::any_of(available.begin(), available.end(), [&](const auto& item){return std::strcmp(item.extensionName,name)==0;});
        };
        for (const auto& e: available) INFO("Extension %s", e.extensionName);
        std::vector<const char*> extensions{XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME, XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME};
        for (const char* e: extensions) if (!supports(e)) throw std::runtime_error(std::string("Missing required extension ")+e);
#ifdef LI4WEI_CAPTURE
        constexpr bool supportsSystemBoundary = false;
#else
        const bool supportsSystemBoundary = supports(PicoSystemBoundary::extension);
#endif
        if (supportsSystemBoundary) extensions.push_back(PicoSystemBoundary::extension);
#ifdef LI4WEI_ROOM_SCAN
        const bool roomMesh=supports(XR_EXT_FUTURE_EXTENSION_NAME) && supports(XR_BD_SPATIAL_SENSING_EXTENSION_NAME)
            && supports(XR_BD_SPATIAL_MESH_EXTENSION_NAME);
        const bool roomPlanes=roomMesh && supports(XR_BD_SPATIAL_PLANE_EXTENSION_NAME);
        if(roomMesh) {
            extensions.push_back(XR_EXT_FUTURE_EXTENSION_NAME);
            extensions.push_back(XR_BD_SPATIAL_SENSING_EXTENSION_NAME);
            extensions.push_back(XR_BD_SPATIAL_MESH_EXTENSION_NAME);
            if(roomPlanes) extensions.push_back(XR_BD_SPATIAL_PLANE_EXTENSION_NAME);
        }
#endif
        const bool supportsLocalFloor = supports(XR_EXT_LOCAL_FLOOR_EXTENSION_NAME);
        if (supportsLocalFloor) extensions.push_back(XR_EXT_LOCAL_FLOOR_EXTENSION_NAME);
        const auto passthroughExtension = std::find_if(available.begin(), available.end(), [](const auto& e) {
            return std::strcmp(e.extensionName, XR_FB_PASSTHROUGH_EXTENSION_NAME) == 0;
        });
#ifdef LI4WEI_CAPTURE
        constexpr bool supportsPassthrough = false;
#else
        const bool supportsPassthrough = passthroughExtension != available.end();
#endif
        if (supportsPassthrough) extensions.push_back(XR_FB_PASSTHROUGH_EXTENSION_NAME);
        const bool handTracking = supports(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
        if (handTracking) extensions.push_back(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
        const bool handDataSource = handTracking && supports(XR_EXT_HAND_TRACKING_DATA_SOURCE_EXTENSION_NAME);
        if (handDataSource) extensions.push_back(XR_EXT_HAND_TRACKING_DATA_SOURCE_EXTENSION_NAME);
        const bool picoControllers = supports(XR_BD_CONTROLLER_INTERACTION_EXTENSION_NAME);
        const bool ultraControllers = supports(XR_BD_ULTRA_CONTROLLER_INTERACTION_EXTENSION_NAME);
        if (picoControllers) extensions.push_back(XR_BD_CONTROLLER_INTERACTION_EXTENSION_NAME);
        if (ultraControllers) extensions.push_back(XR_BD_ULTRA_CONTROLLER_INTERACTION_EXTENSION_NAME);
        XrInstanceCreateInfoAndroidKHR androidInfo{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        androidInfo.applicationVM = app->activity->vm; androidInfo.applicationActivity = app->activity->clazz;
        XrInstanceCreateInfo create{XR_TYPE_INSTANCE_CREATE_INFO}; create.next = &androidInfo;
        std::strcpy(create.applicationInfo.applicationName, "Fourthward");
        std::strcpy(create.applicationInfo.engineName, "Fourthward Native OpenXR");
        create.applicationInfo.applicationVersion = 1; create.applicationInfo.apiVersion = XR_MAKE_VERSION(1,0,0);
        create.enabledExtensionCount = extensions.size(); create.enabledExtensionNames = extensions.data();
        XR_CHECK(xrCreateInstance(&create, &instance));
        XrInstanceProperties properties{XR_TYPE_INSTANCE_PROPERTIES}; XR_CHECK(xrGetInstanceProperties(instance, &properties));
        INFO("Runtime=%s version=%u.%u.%u", properties.runtimeName, XR_VERSION_MAJOR(properties.runtimeVersion), XR_VERSION_MINOR(properties.runtimeVersion), XR_VERSION_PATCH(properties.runtimeVersion));
        XrSystemGetInfo systemInfo{XR_TYPE_SYSTEM_GET_INFO}; systemInfo.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
        XR_CHECK(xrGetSystem(instance, &systemInfo, &system));
        PFN_xrGetOpenGLESGraphicsRequirementsKHR requirementsFunction = nullptr;
        XR_CHECK(xrGetInstanceProcAddr(instance, "xrGetOpenGLESGraphicsRequirementsKHR", reinterpret_cast<PFN_xrVoidFunction*>(&requirementsFunction)));
        XrGraphicsRequirementsOpenGLESKHR requirements{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
        XR_CHECK(requirementsFunction(instance, system, &requirements));
        INFO("Required GLES %u.%u to %u.%u", XR_VERSION_MAJOR(requirements.minApiVersionSupported),XR_VERSION_MINOR(requirements.minApiVersionSupported),XR_VERSION_MAJOR(requirements.maxApiVersionSupported),XR_VERSION_MINOR(requirements.maxApiVersionSupported));
        initEgl();
        XrGraphicsBindingOpenGLESAndroidKHR binding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
        binding.display = display; binding.config = config; binding.context = context;
        XrSessionCreateInfo sessionInfo{XR_TYPE_SESSION_CREATE_INFO}; sessionInfo.next = &binding; sessionInfo.systemId = system;
        XR_CHECK(xrCreateSession(instance, &sessionInfo, &session));
        if (supportsSystemBoundary) systemBoundary.initialize(instance);
#ifdef LI4WEI_ROOM_SCAN
        if(roomMesh) sensing.initialize(instance,session,roomPlanes);
#endif
        if (supportsPassthrough) passthrough.initialize(instance, system, session, passthroughExtension->extensionVersion);
        XR_CHECK(xrEnumerateEnvironmentBlendModes(instance, system, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 0, &count, nullptr));
        std::vector<XrEnvironmentBlendMode> blendModes(count);
        XR_CHECK(xrEnumerateEnvironmentBlendModes(instance, system, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,count,&count,blendModes.data()));
        alphaBlendSupported = std::find(blendModes.begin(), blendModes.end(), XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND) != blendModes.end();
        INFO("Room view supports alpha blend=%d FB passthrough revision=%u", alphaBlendSupported,
             supportsPassthrough ? passthroughExtension->extensionVersion : 0u);
        if (std::find(blendModes.begin(), blendModes.end(), XR_ENVIRONMENT_BLEND_MODE_OPAQUE) == blendModes.end())
            throw std::runtime_error("Runtime does not support OPAQUE stereo VR");
        XR_CHECK(xrEnumerateReferenceSpaces(session,0,&count,nullptr));
        std::vector<XrReferenceSpaceType> spaces(count);
        XR_CHECK(xrEnumerateReferenceSpaces(session,count,&count,spaces.data()));
        const auto hasSpace = [&](XrReferenceSpaceType candidate) {
            return std::find(spaces.begin(), spaces.end(), candidate) != spaces.end();
        };
        if (hasSpace(XR_REFERENCE_SPACE_TYPE_STAGE)) trackingSpaceType = XR_REFERENCE_SPACE_TYPE_STAGE;
        else if (supportsLocalFloor && hasSpace(XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR_EXT)) trackingSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR_EXT;
        else trackingSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
        XrReferenceSpaceCreateInfo reference{XR_TYPE_REFERENCE_SPACE_CREATE_INFO}; reference.referenceSpaceType=trackingSpaceType; reference.poseInReferenceSpace.orientation.w=1;
        XR_CHECK(xrCreateReferenceSpace(session,&reference,&space));
        INFO("Reference space type=%d OPAQUE native VR", trackingSpaceType);
        reference.referenceSpaceType=XR_REFERENCE_SPACE_TYPE_VIEW;
        XR_CHECK(xrCreateReferenceSpace(session,&reference,&headSpace));
        input.initialize(instance, system, session, handTracking, handDataSource, picoControllers, ultraControllers);
        createSwapchains(); createGraphics();
        initialized=true; INFO("Native OpenXR initialized, waiting for READY");
    }
    void createSwapchains() {
        uint32_t count=0;
        XR_CHECK(xrEnumerateViewConfigurationViews(instance,system,XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,0,&count,nullptr));
        if(count!=stereoEyeCount)throw std::runtime_error("Expected stereo view count 2");
        std::vector<XrViewConfigurationView> configurations(count,{XR_TYPE_VIEW_CONFIGURATION_VIEW});
        XR_CHECK(xrEnumerateViewConfigurationViews(instance,system,XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,count,&count,configurations.data()));
        views.resize(count,{XR_TYPE_VIEW}); swapchains.resize(count);
        uint32_t formatCount=0;XR_CHECK(xrEnumerateSwapchainFormats(session,0,&formatCount,nullptr));
        std::vector<int64_t> formats(formatCount);XR_CHECK(xrEnumerateSwapchainFormats(session,formatCount,&formatCount,formats.data()));
        // Prefer sRGB storage to avoid banding in the dark environment; the fragment shaders
        // still output linear light, which the GLES sRGB framebuffer encodes automatically.
        int64_t format=GL_SRGB8_ALPHA8;
        if(std::find(formats.begin(),formats.end(),format)==formats.end())format=GL_RGBA8;
        if(std::find(formats.begin(),formats.end(),format)==formats.end())throw std::runtime_error("No RGBA8 OpenXR swapchain format");
        for(size_t eye=0;eye<swapchains.size();++eye){
            auto& target=swapchains[eye];const auto& rec=configurations[eye];
            target.width=rec.recommendedImageRectWidth;target.height=rec.recommendedImageRectHeight;
            XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
            info.usageFlags=XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT;info.format=format;
            info.sampleCount=1;info.width=target.width;info.height=target.height;info.faceCount=1;info.arraySize=1;info.mipCount=1;
            XR_CHECK(xrCreateSwapchain(session, &info, &target.handle));
            uint32_t imageCount=0;XR_CHECK(xrEnumerateSwapchainImages(target.handle,0,&imageCount,nullptr));
            target.images.resize(imageCount,{XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
            XR_CHECK(xrEnumerateSwapchainImages(target.handle,imageCount,&imageCount,reinterpret_cast<XrSwapchainImageBaseHeader*>(target.images.data())));
            INFO("Eye %zu swapchain=%dx%d images=%u format=%lld",eye,target.width,target.height,imageCount,static_cast<long long>(format));
        }
        createEyeFramebuffers(static_cast<GLenum>(format));
    }
    void deleteEyeFramebuffers() {
        for (auto& eye : swapchains) {
            glDeleteFramebuffers(eye.framebuffers.size(), eye.framebuffers.data());
            eye.framebuffers.clear();
        }
        glDeleteFramebuffers(1, &msaaFramebuffer);
        glDeleteFramebuffers(1, &resolveFramebuffer);
        glDeleteTextures(1, &resolvedEye);
        glDeleteRenderbuffers(1, &msaaColor);
        glDeleteRenderbuffers(1, &eyeDepth);
        msaaFramebuffer = msaaColor = eyeDepth = resolveFramebuffer = resolvedEye = 0;
    }
    bool eyeFramebufferComplete(int expectedSamples) {
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return false;
        // Some GLES translators expose the render-to-texture entry points but silently
        // create a single-sample target. Check the actual draw framebuffer before using it.
        GLint actualSamples = 0;
        glGetIntegerv(GL_SAMPLES, &actualSamples);
        return std::max(1, actualSamples) == expectedSamples;
    }
    bool tryEyeFramebuffers(GLenum format, GLsizei samples, EyeResolve resolve, int width, int height) {
        // Both eyes reuse the same transient storage and can have different viewports.
        glGenRenderbuffers(1, &eyeDepth);
        glBindRenderbuffer(GL_RENDERBUFFER, eyeDepth);
        if (resolve == EyeResolve::RenderToTexture) {
            allocateTileStorage(GL_RENDERBUFFER, samples, GL_DEPTH_COMPONENT24, width, height);
        } else if (resolve == EyeResolve::Blit) {
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, GL_DEPTH_COMPONENT24, width, height);
            glGenRenderbuffers(1, &msaaColor);
            glBindRenderbuffer(GL_RENDERBUFFER, msaaColor);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, format, width, height);
            glGenFramebuffers(1, &msaaFramebuffer);
            glBindFramebuffer(GL_FRAMEBUFFER, msaaFramebuffer);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, msaaColor);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, eyeDepth);
            if (!eyeFramebufferComplete(samples)) return false;
            glGenTextures(1, &resolvedEye);
            glBindTexture(GL_TEXTURE_2D, resolvedEye);
            glTexStorage2D(GL_TEXTURE_2D, 1, format, width, height);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glGenFramebuffers(1, &resolveFramebuffer);
            glBindFramebuffer(GL_FRAMEBUFFER, resolveFramebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, resolvedEye, 0);
            if (!eyeFramebufferComplete(1)) return false;
        } else {
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, width, height);
        }
        for (auto& eye : swapchains) {
            eye.framebuffers.resize(eye.images.size());
            glGenFramebuffers(eye.framebuffers.size(), eye.framebuffers.data());
            for (size_t i = 0; i < eye.images.size(); ++i) {
                glBindFramebuffer(GL_FRAMEBUFFER, eye.framebuffers[i]);
                const GLuint texture = eye.images[i].image;
                if (resolve == EyeResolve::RenderToTexture) {
                    attachMultisampleTexture(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0, samples);
                } else {
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
                }
                if (resolve != EyeResolve::Blit)
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, eyeDepth);
                if (!eyeFramebufferComplete(resolve == EyeResolve::Blit ? 1 : samples)) return false;
            }
        }
        return true;
    }
    void createEyeFramebuffers(GLenum format) {
        GLint extensionCount = 0, maxSamples = 0;
        glGetIntegerv(GL_NUM_EXTENSIONS, &extensionCount);
        glGetIntegerv(GL_MAX_SAMPLES, &maxSamples);
        for (GLint i = 0; i < extensionCount; ++i) {
            const char* name = reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, i));
            if (std::strcmp(name, "GL_EXT_multisampled_render_to_texture") == 0) {
                attachMultisampleTexture = reinterpret_cast<PFNGLFRAMEBUFFERTEXTURE2DMULTISAMPLEEXTPROC>(
                    eglGetProcAddress("glFramebufferTexture2DMultisampleEXT"));
                allocateTileStorage = reinterpret_cast<PFNGLRENDERBUFFERSTORAGEMULTISAMPLEEXTPROC>(
                    eglGetProcAddress("glRenderbufferStorageMultisampleEXT"));
                break;
            }
        }
        int width = 0, height = 0;
        for (const auto& eye : swapchains) {
            width = std::max(width, eye.width);
            height = std::max(height, eye.height);
        }
        auto configure = [&](int samples, EyeResolve mode, const char* label) {
            const bool complete = tryEyeFramebuffers(format, samples, mode, width, height);
            const GLenum error = glGetError();
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            if (complete && error == GL_NO_ERROR) {
                INFO("Stereo eye rendering: %dx samples (%s)", samples, label);
                return true;
            }
            INFO("Eye framebuffer unavailable: %dx %s (GL error 0x%x)", samples, label, error);
            deleteEyeFramebuffers();
            while (glGetError() != GL_NO_ERROR) {}
            return false;
        };
        for (int samples : {4, 2}) {
            if (samples > maxSamples) continue;
            if (attachMultisampleTexture && allocateTileStorage &&
                configure(samples, EyeResolve::RenderToTexture, "render to texture")) return;
            if (configure(samples, EyeResolve::Blit, "texture resolve")) return;
        }
        if (configure(1, EyeResolve::Direct, "direct")) return;
        throw std::runtime_error("No complete stereo eye framebuffer");
    }
    void createGraphics(){
        worldProgram=program(worldVertex,worldFragment);uiProgram=program(uiVertex,uiFragment);
        glUseProgram(worldProgram);
        worldMvpUniform = glGetUniformLocation(worldProgram, "uMvp");
        glUniform1i(glGetUniformLocation(worldProgram, "uLinearize"), GL_TRUE);
        glUseProgram(uiProgram);
        uiViewProjection = glGetUniformLocation(uiProgram, "uViewProjection");
        glUniform1i(glGetUniformLocation(uiProgram, "uLinearize"), GL_TRUE);
        glUniform1i(glGetUniformLocation(uiProgram, "uTexture"), 0);
        glUniform1i(glGetUniformLocation(uiProgram, "uHud"), 1);
        feedbackProgram = program(feedbackVertex, feedbackFragment);
        feedbackTint = glGetUniformLocation(feedbackProgram, "uTint");
        feedbackFov = glGetUniformLocation(feedbackProgram, "uFovTangents");
        feedbackExtent = glGetUniformLocation(feedbackProgram, "uPeripheralExtent");
        feedbackFade = glGetUniformLocation(feedbackProgram, "uSceneFade");
        if (msaaFramebuffer) {
            presentProgram = program(presentVertex, presentFragment);
            glUseProgram(presentProgram);
            glUniform1i(glGetUniformLocation(presentProgram, "uResolvedEye"), 0);
        }
        exhibitProgram=program(exhibitVertex,exhibitFragment);
        exhibitMvp=glGetUniformLocation(exhibitProgram,"uMvp");
        exhibitMatrix=glGetUniformLocation(exhibitProgram,"uProjection4");
        exhibitCenter=glGetUniformLocation(exhibitProgram,"uCenterAndFocal");
        glGenVertexArrays(1,&worldVao);glGenBuffers(1,&worldVbo);glBindVertexArray(worldVao);glBindBuffer(GL_ARRAY_BUFFER,worldVbo);
        glEnableVertexAttribArray(0);glVertexAttribPointer(0,3,GL_FLOAT,GL_FALSE,7*sizeof(float),nullptr);
        glEnableVertexAttribArray(1);glVertexAttribPointer(1,4,GL_FLOAT,GL_FALSE,7*sizeof(float),reinterpret_cast<void*>(3*sizeof(float)));
        glGenVertexArrays(1, &referenceVao);
        glGenBuffers(1, &referenceVbo);
        glBindVertexArray(referenceVao);
        glBindBuffer(GL_ARRAY_BUFFER, referenceVbo);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 7 * sizeof(float), nullptr);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, 7 * sizeof(float), reinterpret_cast<void*>(3 * sizeof(float)));
        glGenVertexArrays(1, &sandboxVao);
        glGenBuffers(1, &sandboxVbo);
        glBindVertexArray(sandboxVao);
        glBindBuffer(GL_ARRAY_BUFFER, sandboxVbo);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 7 * sizeof(float), nullptr);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, 7 * sizeof(float), reinterpret_cast<void*>(3 * sizeof(float)));
        glGenVertexArrays(1, &boundaryVao);
        glGenBuffers(1, &boundaryVbo);
        glBindVertexArray(boundaryVao);
        glBindBuffer(GL_ARRAY_BUFFER, boundaryVbo);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 7*sizeof(float), nullptr);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, 7*sizeof(float), reinterpret_cast<void*>(3*sizeof(float)));
        glGenVertexArrays(1, &handsVao);
        glGenBuffers(1, &handsVbo);
        glGenBuffers(1, &handsEbo);
        glBindVertexArray(handsVao);
        glBindBuffer(GL_ARRAY_BUFFER, handsVbo);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, handsEbo);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(TrackedHandsMesh::Vertex), nullptr);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(TrackedHandsMesh::Vertex),
                              reinterpret_cast<void*>(offsetof(TrackedHandsMesh::Vertex, color)));
        glGenVertexArrays(1,&effectsVao);glGenBuffers(1,&effectsVbo);glBindVertexArray(effectsVao);glBindBuffer(GL_ARRAY_BUFFER,effectsVbo);
        glEnableVertexAttribArray(0);glVertexAttribPointer(0,3,GL_FLOAT,GL_FALSE,7*sizeof(float),nullptr);
        glEnableVertexAttribArray(1);glVertexAttribPointer(1,4,GL_FLOAT,GL_FALSE,7*sizeof(float),reinterpret_cast<void*>(3*sizeof(float)));
        glGenVertexArrays(1,&uiVao);glGenBuffers(1,&uiVbo);glBindVertexArray(uiVao);glBindBuffer(GL_ARRAY_BUFFER,uiVbo);
        // One instance carries its model, atlas bounds and opacity. Keep painter's order
        // and share the instance buffer across both eyes.
        for (GLuint attribute = 0; attribute < 6; ++attribute) {
            glEnableVertexAttribArray(attribute);
            glVertexAttribPointer(attribute, attribute == 5 ? 1 : 4, GL_FLOAT, GL_FALSE,
                                  uiQuadStride * sizeof(float),
                                  reinterpret_cast<void*>(attribute * 4 * sizeof(float)));
            glVertexAttribDivisor(attribute, 1);
        }
        std::array<GLuint, 2> textures{};
        glGenTextures(textures.size(), textures.data());
        uiTexture = textures[0];
        hudTexture = textures[1];
        for (const auto texture : textures) {
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            // Both atlases leave a gutter between tiles through level 3.
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 3);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        }
        // Diagnostic geometry is replaced atomically by the bridge's first world snapshot.
        const float triangle[]={-.5f,1,-2,1,.85f,0,1, .5f,1,-2,.2f,.8f,.8f,1, 0,2,-2,1,1,1,1};
        glBindBuffer(GL_ARRAY_BUFFER,worldVbo);glBufferData(GL_ARRAY_BUFFER,sizeof(triangle),triangle,GL_STATIC_DRAW);
        worldAnnotationFirst = worldCount = 3;
        glBindVertexArray(0);
#if defined(SIXTH_FACE_XR)
        director.create(app->activity->assetManager);
#elif defined(LI4WEI_MATERIAL_REVIEW)
        material.create();
#endif
        cinema.create();
        env->CallVoidMethod(bridge, cinemaTextureMethod, static_cast<jint>(cinema.texture));
        javaCheck("cinema texture");
    }
    void setInputFocus(bool focused){
        if(xrInputFocused==focused)return;
        xrInputFocused=focused;
#ifdef LI4WEI_ROOM_SCAN
        if(!focused) sensing.reset();
#endif
        nextBoundaryCheck = 0;
        if(bridge&&focusMethod){env->CallVoidMethod(bridge,focusMethod,focused?JNI_TRUE:JNI_FALSE);javaCheck("XR input focus");}
    }
    void refreshStageBounds() {
        XrExtent2Df extent{};
        stageBounds = {};
        if (trackingSpaceType == XR_REFERENCE_SPACE_TYPE_STAGE &&
            xrGetReferenceSpaceBoundsRect(session, trackingSpaceType, &extent) == XR_SUCCESS)
            stageBounds = extent;
    }
    void events(){
        XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
        while(xrPollEvent(instance,&event)==XR_SUCCESS){
            if(event.type==XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED){
                const auto& changed=*reinterpret_cast<XrEventDataSessionStateChanged*>(&event);state=changed.state;
                INFO("Session state=%d",state);
                if(state==XR_SESSION_STATE_READY){XrSessionBeginInfo begin{XR_TYPE_SESSION_BEGIN_INFO};begin.primaryViewConfigurationType=XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;XR_CHECK(xrBeginSession(session,&begin));running=true;previousTime=0;refreshStageBounds();}
                else if(state==XR_SESSION_STATE_FOCUSED){refreshStageBounds();}
                else if(state==XR_SESSION_STATE_STOPPING){setInputFocus(false);passthroughActive=passthrough.setVisible(false);running=false;XR_CHECK(xrEndSession(session));}
                else if(state==XR_SESSION_STATE_EXITING||state==XR_SESSION_STATE_LOSS_PENDING){running=false;quit=true;}
                // FOCUSED is restored only with valid views AND a valid head pose below.
                // Android window focus remains an independent condition in the bridge.
                if(state!=XR_SESSION_STATE_FOCUSED)setInputFocus(false);
            }else if(event.type==XR_TYPE_EVENT_DATA_INTERACTION_PROFILE_CHANGED){
                input.hapticBindingsDirty = true;
            }else if(event.type==XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING){
                const auto& change = *reinterpret_cast<const XrEventDataReferenceSpaceChangePending*>(&event);
                if(change.referenceSpaceType==trackingSpaceType) spaceChanges.push_back(change);
            }else if(event.type==XR_TYPE_EVENT_DATA_PASSTHROUGH_STATE_CHANGED_FB){
                passthrough.stateChanged(reinterpret_cast<const XrEventDataPassthroughStateChangedFB*>(&event)->flags);
            }else if(event.type==XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING){quit=true;}
            event={XR_TYPE_EVENT_DATA_BUFFER};
        }
    }
    jfloatArray array(const float* values,size_t count){
        auto result=env->NewFloatArray(static_cast<jsize>(count));
        if(!result)throw std::runtime_error("Java float array allocation failed");
        env->SetFloatArrayRegion(result,0,static_cast<jsize>(count),values);return result;
    }
    jfloatArray frameInput(InputArray slot, const float* values, jsize count) {
        auto& result = inputArrays[slot];
        if (!result) {
            const auto local = env->NewFloatArray(count);
            javaCheck("frame input allocation");
            result = static_cast<jfloatArray>(env->NewGlobalRef(local));
            env->DeleteLocalRef(local);
            javaCheck("frame input reference");
        }
        // The bridge consumes these samples synchronously and stores decoded poses.
        env->SetFloatArrayRegion(result, 0, count, values);
        return result;
    }

    GLsizei uploadTriangles(jfloatArray vertices, GLuint buffer, GLenum usage) {
        const jsize floats = env->GetArrayLength(vertices);
        if (floats % 21 != 0) throw std::runtime_error("Expected xyzrgba triangles");
        if (floats) {
            jfloat* data = env->GetFloatArrayElements(vertices, nullptr);
            if (!data) {
                javaCheck("triangle data");
                throw std::runtime_error("Cannot read triangle data");
            }
            glBindBuffer(GL_ARRAY_BUFFER, buffer);
            glBufferData(GL_ARRAY_BUFFER, floats * sizeof(float), data, usage);
            env->ReleaseFloatArrayElements(vertices, data, JNI_ABORT);
        }
        return floats / 7;
    }

    void uploadUiBitmap(jobject bitmap, GLuint texture, AtlasSize& size, jint y = 0) {
        AndroidBitmapInfo info{};
        if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
            throw std::runtime_error("UI bitmap must be ARGB_8888");
        // Keep the original UVs and mip chain. Only the supplied rows are replaced.
        if (y < 0 || (y && !size.width) || (size.width &&
            (info.width > size.width || info.height > size.height ||
             static_cast<uint32_t>(y) > size.height - info.height)))
            throw std::runtime_error("UI update outside allocated atlas");
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("UI bitmap lock failed");
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, info.stride / 4);
        if (!size.width) {
            glTexStorage2D(GL_TEXTURE_2D, 4, GL_RGBA8, info.width, info.height);
            size = {info.width, info.height};
        }
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, y, info.width, info.height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        AndroidBitmap_unlockPixels(env, bitmap);
        glGenerateMipmap(GL_TEXTURE_2D);
        if (!recycleBitmap) {
            const jclass bitmapClass = env->GetObjectClass(bitmap);
            recycleBitmap = env->GetMethodID(bitmapClass, "recycle", "()V");
            env->DeleteLocalRef(bitmapClass);
            javaCheck("bitmap recycle lookup");
        }
        env->CallVoidMethod(bitmap, recycleBitmap);
        javaCheck("bitmap recycle");
    }

    void updateBridge(XrTime time){
        if (env->PushLocalFrame(24) < 0) {
            javaCheck("frame references");
            throw std::runtime_error("Cannot create JNI frame");
        }
        try{
            while (!spaceChanges.empty() && spaceChanges.front().changeTime <= time) {
                const auto change = spaceChanges.front();
                spaceChanges.pop_front();
                const auto& p = change.poseInPreviousSpace.position;
                const auto& q = change.poseInPreviousSpace.orientation;
                const float transform[] = {p.x, p.y, p.z, q.x, q.y, q.z, q.w};
                env->CallVoidMethod(bridge, spaceChangedMethod, change.poseValid ? array(transform, 7) : nullptr);
                javaCheck("play area origin change");
#ifdef LI4WEI_ROOM_SCAN
                sensing.reset();
#endif
                nextBoundaryCheck = 0;
            }
            XrSpaceLocation head{XR_TYPE_SPACE_LOCATION};XR_CHECK(xrLocateSpace(headSpace,space,time,&head));
            jfloatArray javaHead=nullptr;
            const auto valid=XR_SPACE_LOCATION_POSITION_VALID_BIT|XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;
            setInputFocus(state==XR_SESSION_STATE_FOCUSED&&(head.locationFlags&valid)==valid);
#ifdef LI4WEI_ROOM_SCAN
            if (xrInputFocused) {
                const jint request=env->CallIntMethod(bridge,roomRequestMethod,sensing.support());
                javaCheck("room request");
                sensing.update(request,space,time,[&](int epoch,int source,const auto& xyz,const auto& indices,const auto& labels) {
                    auto ints=[&](const auto& values) {
                        auto result=env->NewIntArray(values.size());
                        if(result && !values.empty()) env->SetIntArrayRegion(result,0,values.size(),values.data());
                        javaCheck("room indices");
                        return result;
                    };
                    const auto vertices=xyz.empty()?nullptr:array(xyz.data(),xyz.size());
                    const auto ids=indices.empty()?nullptr:ints(indices);
                    const auto kinds=labels.empty()?nullptr:ints(labels);
                    env->CallVoidMethod(bridge,roomDataMethod,epoch,source,vertices,ids,kinds);
                    javaCheck("room geometry");
                });
            }
#endif
            if (xrInputFocused && time >= nextBoundaryCheck) {
                refreshStageBounds();
                if (systemBoundary.refresh(session, space, nextBoundaryCheck == 0)) {
                    const auto& xyz = systemBoundary.snapshot;
                    env->CallVoidMethod(bridge, boundaryChangedMethod, xyz.empty() ? nullptr : array(xyz.data(), xyz.size()));
                    javaCheck("PICO system boundary update");
                }
                nextBoundaryCheck = time + 1000000000LL;
            }
            if((head.locationFlags&valid)==valid){
                const auto& p=head.pose.position;const auto& q=head.pose.orientation;
                const float packed[]={p.x,p.y,p.z,q.x,q.y,q.z,q.w,stageBounds.width,stageBounds.height,
                    trackingSpaceType != XR_REFERENCE_SPACE_TYPE_LOCAL ? 1.f : 0.f, passthroughActive ? 1.f : 0.f};
                javaHead=frameInput(Head, packed, 11);
#ifndef LI4WEI_CAPTURE
                if(frames%90==0 || std::abs(p.x-lastLoggedHead.x)+std::abs(p.y-lastLoggedHead.y)+std::abs(p.z-lastLoggedHead.z)>.25f){
                    INFO("Pose frame=%llu valid=1 xyz=(%.3f,%.3f,%.3f) q=(%.3f,%.3f,%.3f,%.3f)",static_cast<unsigned long long>(frames),p.x,p.y,p.z,q.x,q.y,q.z,q.w);lastLoggedHead=p;
                }
#endif
            }else if(frames%90==0)INFO("Pose valid=0 flags=%llu",static_cast<unsigned long long>(head.locationFlags));
            auto sample = input.sample(space,time,xrInputFocused);
#ifdef SIXTH_FACE_XR
            if (xrInputFocused) sample.controls[5] = float(int(sample.controls[5]) | keyboardMask);
            keyboardMask = 0;
#endif
            jfloatArray leftHand = sample.handValid[0] ? frameInput(LeftHand, sample.joints[0].data(), sample.joints[0].size()) : nullptr;
            jfloatArray rightHand = sample.handValid[1] ? frameInput(RightHand, sample.joints[1].data(), sample.joints[1].size()) : nullptr;
#ifdef LI4WEI_CAPTURE
            // Preserve exact frame timing for velocity measurements, including dropped frames.
            const jlong frameTime = static_cast<jlong>(time);
#else
            const float frameTime=previousTime?std::clamp(static_cast<float>((time-previousTime)*1e-9),0.f,.05f):1.f/72.f;
#endif
            previousTime=time;
            const auto controls = frameInput(Controls, sample.controls.data(), sample.controls.size());
            javaCheck("frame inputs");
            jobject frame=env->CallObjectMethod(bridge,frameMethod,frameTime,javaHead,leftHand,rightHand,controls);javaCheck("frame");
            if(!frame)throw std::runtime_error("VrGameBridge.frame returned null");
#if defined(SIXTH_FACE_XR)
            auto review = static_cast<jfloatArray>(env->GetObjectField(bridge, reviewState));
            if (!review || env->GetArrayLength(review) != static_cast<jsize>(reviewValues.size()))
                throw std::runtime_error("Invalid spatial review controls");
            env->GetFloatArrayRegion(review, 0, reviewValues.size(), reviewValues.data());
#elif defined(LI4WEI_MATERIAL_REVIEW)
            auto finish = static_cast<jfloatArray>(env->CallObjectMethod(bridge, reviewSurface));
            javaCheck("reviewSurface");
            if (!finish || env->GetArrayLength(finish) != static_cast<jsize>(finishOrigin.size()))
                throw std::runtime_error("Invalid material review origin");
            env->GetFloatArrayRegion(finish, 0, finishOrigin.size(), finishOrigin.data());
#endif
            if(!verticesField){
                jclass klass=env->GetObjectClass(frame);
                verticesField=env->GetFieldID(klass,"worldVertices","[F");bitmapField=env->GetFieldID(klass,"uiBitmap","Landroid/graphics/Bitmap;");quadsField=env->GetFieldID(klass,"uiQuads","[F");effectsField=env->GetFieldID(klass,"effectsVertices","[F");
                hudBitmapField = env->GetFieldID(klass, "hudBitmap", "Landroid/graphics/Bitmap;");
                bitmapYField = env->GetFieldID(klass, "uiBitmapY", "I");
                referenceVerticesField = env->GetFieldID(klass, "referenceVertices", "[F");
                sandboxVerticesField = env->GetFieldID(klass, "sandboxVertices", "[F");
                referencePlaneFirstField = env->GetFieldID(klass, "referencePlaneFirstVertex", "I");
                worldAnnotationFirstField = env->GetFieldID(klass, "worldAnnotationFirstVertex", "I");
                boundaryField = env->GetFieldID(klass, "boundaryVertices", "[F");
                showHandsField = env->GetFieldID(klass, "showTrackedHands", "Z");
                controllerPulseField=env->GetFieldID(klass,"controllerPulseMs","I");
                worldModelField=env->GetFieldID(klass,"worldModel","[F");
                worldGeometryOffsetField = env->GetFieldID(klass, "worldGeometryOffset", "[F");
                exhibitProjectionField=env->GetFieldID(klass,"exhibitProjection","[F");
                pullGlowField = env->GetFieldID(klass, "pullGlow", "Z");
                physicalWarningField = env->GetFieldID(klass, "physicalWarning", "F");
                calibrationPreviewField = env->GetFieldID(klass, "calibrationPreview", "Z");
                cinemaOpacityField = env->GetFieldID(klass, "cinemaOpacity", "F");
                cinemaModelField = env->GetFieldID(klass, "cinemaModel", "[F");
                cinemaUvField = env->GetFieldID(klass, "cinemaUv", "[F");
                sceneFadeField = env->GetFieldID(klass, "sceneFade", "F");
                lightEnvironmentField=env->GetFieldID(klass,"lightEnvironment","Z");javaCheck("frame fields");
            }
            cinema.opacity = std::min(env->GetFloatField(frame, cinemaOpacityField), 1.f);
            sceneFade = cinema.active() ? 0.f : std::clamp(env->GetFloatField(frame, sceneFadeField), 0.f, 1.f);
            cinema.ready = false;
            if (cinema.active() && cinema.texture) {
                const auto readMatrix = [&](jfieldID field, Matrix& matrix) {
                    const auto data = static_cast<jfloatArray>(env->GetObjectField(frame, field));
                    const auto size = static_cast<jsize>(matrix.size());
                    if (!data || env->GetArrayLength(data) != size) return false;
                    env->GetFloatArrayRegion(data, 0, size, matrix.data());
                    return true;
                };
                cinema.ready = readMatrix(cinemaModelField, cinema.model) && readMatrix(cinemaUvField, cinema.uv);
            }
            auto boundary = static_cast<jfloatArray>(env->GetObjectField(frame, boundaryField));
            if (boundary) {
                const jsize size = env->GetArrayLength(boundary);
                if (size % 21 != 0) throw std::runtime_error("Invalid boundary triangles");
                boundaryCount = size / 7;
                if (size) {
                    jfloat* data = env->GetFloatArrayElements(boundary, nullptr);
                    glBindBuffer(GL_ARRAY_BUFFER, boundaryVbo);
                    glBufferData(GL_ARRAY_BUFFER, size * sizeof(float), data, GL_DYNAMIC_DRAW);
                    env->ReleaseFloatArrayElements(boundary, data, JNI_ABORT);
                }
            }
            hands.clear();
            if (!cinema.active() && (sample.handValid[0] || sample.handValid[1]) && env->GetBooleanField(frame, showHandsField)) {
                for (size_t hand = 0; hand < sample.joints.size(); ++hand) {
                    if (sample.handValid[hand]) hands.addHand(sample.joints[hand].data());
                }
            }
            if (hands.indexCount()) {
                glBindBuffer(GL_ARRAY_BUFFER, handsVbo);
                glBufferData(GL_ARRAY_BUFFER, hands.vertexCount() * sizeof(TrackedHandsMesh::Vertex),
                             hands.vertices(), GL_STREAM_DRAW);
                if (hands.indexLayout() != uploadedHandIndexLayout) {
                    glBindVertexArray(handsVao);
                    glBufferData(GL_ELEMENT_ARRAY_BUFFER, hands.indexCount() * sizeof(TrackedHandsMesh::Index),
                                 hands.indices(), GL_STREAM_DRAW);
                    uploadedHandIndexLayout = hands.indexLayout();
                }
            }
            const jint pulseMs = env->GetIntField(frame, controllerPulseField);
            if (xrInputFocused && pulseMs > 0) input.pulse(pulseMs);
            const auto vertices = static_cast<jfloatArray>(env->GetObjectField(frame, verticesField));
            if (vertices) {
                worldCount = uploadTriangles(vertices, worldVbo, GL_DYNAMIC_DRAW);
                if (worldCount) ++worldUploads;
                worldAnnotationFirst = env->GetIntField(frame, worldAnnotationFirstField);
                if (worldAnnotationFirst < 0 || worldAnnotationFirst > worldCount || worldAnnotationFirst % 3)
                    throw std::runtime_error("Invalid world annotation vertex offset");
            }
            const auto references = static_cast<jfloatArray>(env->GetObjectField(frame, referenceVerticesField));
            if (references) {
                referenceCount = uploadTriangles(references, referenceVbo, GL_STREAM_DRAW);
                if (referenceCount) ++referenceUploads;
                referencePlaneFirst = env->GetIntField(frame, referencePlaneFirstField);
                if (referencePlaneFirst < 0 || referencePlaneFirst > referenceCount || referencePlaneFirst % 3)
                    throw std::runtime_error("Invalid reference plane vertex offset");
            }
            if (const auto sandbox = static_cast<jfloatArray>(env->GetObjectField(frame, sandboxVerticesField))) {
                sandboxCount = uploadTriangles(sandbox, sandboxVbo, GL_STREAM_DRAW);
            }
            const auto model = static_cast<jfloatArray>(env->GetObjectField(frame, worldModelField));
            worldModel = identity;
            if (model) {
                const auto size = static_cast<jsize>(worldModel.size());
                if (env->GetArrayLength(model) != size) throw std::runtime_error("worldModel must be a 4x4 matrix");
                env->GetFloatArrayRegion(model, 0, size, worldModel.data());
            }
            const auto offset = static_cast<jfloatArray>(env->GetObjectField(frame, worldGeometryOffsetField));
            translatedWorldGeometry = offset != nullptr;
            if (offset) {
                const auto size = static_cast<jsize>(worldGeometryOffset.size());
                if (env->GetArrayLength(offset) != size) throw std::runtime_error("Invalid world geometry offset");
                env->GetFloatArrayRegion(offset, 0, size, worldGeometryOffset.data());
            }
            lightEnvironment=env->GetBooleanField(frame,lightEnvironmentField);
            pullGlow = !cinema.active() && env->GetBooleanField(frame, pullGlowField);
            physicalWarning = env->GetFloatField(frame, physicalWarningField);
            calibrationPreview = !cinema.active() && env->GetBooleanField(frame, calibrationPreviewField);
            // Keep tracking noise at the edge of the warning band from toggling the camera.
            const float cameraThreshold = passthroughActive ? .002f : .02f;
            const bool fadeOverRoom = cinema.active() && cinema.opacity < 1.f;
            const bool showRoom = (calibrationPreview || fadeOverRoom || physicalWarning > cameraThreshold) &&
                                  state == XR_SESSION_STATE_FOCUSED;
            passthroughActive = passthrough.setVisible(showRoom);
            auto exhibit=static_cast<jfloatArray>(env->GetObjectField(frame,exhibitProjectionField));
            drawingExhibit=exhibit!=nullptr;
            if(exhibit){
                const auto size=static_cast<jsize>(exhibitProjection.size());
                if(env->GetArrayLength(exhibit)!=size)throw std::runtime_error("exhibitProjection requires a 4D matrix and center/focal vector");
                env->GetFloatArrayRegion(exhibit,0,size,exhibitProjection.data());
            }
            auto effects=static_cast<jfloatArray>(env->GetObjectField(frame,effectsField));
            if(effects){
                const jsize n=env->GetArrayLength(effects);
                if(n%21!=0)throw std::runtime_error("effectsVertices must be xyzrgba triangles");
                effectsCount=n/7;
                if(n){
                    jfloat* data=env->GetFloatArrayElements(effects,nullptr);
                    glBindBuffer(GL_ARRAY_BUFFER,effectsVbo);glBufferData(GL_ARRAY_BUFFER,n*sizeof(float),data,drawingExhibit?GL_STATIC_DRAW:GL_STREAM_DRAW);
                    env->ReleaseFloatArrayElements(effects,data,JNI_ABORT);
                }
            }
            if (const auto bitmap = env->GetObjectField(frame, bitmapField)) {
                const jint y = env->GetIntField(frame, bitmapYField);
                uploadUiBitmap(bitmap, uiTexture, uiSize, y);
                if (y) ++atlasPatches;
                ++textureUploads;
            }
            if (const auto bitmap = env->GetObjectField(frame, hudBitmapField)) {
                uploadUiBitmap(bitmap, hudTexture, hudSize);
                ++hudUploads;
            }
            auto javaQuads=static_cast<jfloatArray>(env->GetObjectField(frame,quadsField));
            const jsize n=javaQuads?env->GetArrayLength(javaQuads):0;
            if(n%uiQuadStride!=0)throw std::runtime_error("uiQuads stride must be 21");
            quads.resize(n);
            if (n) {
                env->GetFloatArrayRegion(javaQuads, 0, n, quads.data());
                glBindBuffer(GL_ARRAY_BUFFER, uiVbo);
                glBufferData(GL_ARRAY_BUFFER, n * sizeof(float), quads.data(), GL_STREAM_DRAW);
            }
            javaCheck("frame arrays");env->PopLocalFrame(nullptr);
        }catch(...){env->PopLocalFrame(nullptr);throw;}
    }
    void drawFeedback(const XrFovf& fov) {
        const float danger = std::clamp(physicalWarning, 0.f, 1.f);
        if (!pullGlow && danger <= 0.f) return;
        glBindVertexArray(0);
        glDisable(GL_DEPTH_TEST);
        glDepthMask(GL_FALSE);
        glEnable(GL_BLEND);
        glUseProgram(feedbackProgram);
        glUniform4f(feedbackFov, std::tan(fov.angleLeft), std::tan(fov.angleRight),
                    std::tan(fov.angleDown), std::tan(fov.angleUp));
        const auto& left = views.front().fov;
        const auto& right = views.back().fov;
        const float x = .5f * (std::tan(right.angleRight) - std::tan(left.angleLeft));
        const float y = .5f * (std::tan(left.angleUp) - std::tan(left.angleDown));
        // On wide-FOV headsets the extreme lens rim can be cropped by the eye box.
        // Keep the crest within about 42 degrees horizontally and 40 vertically.
        glUniform2f(feedbackExtent, std::clamp(x, .4f, .96f), std::clamp(y, .4f, .90f));
        if (passthroughActive && !calibrationPreview && danger > 0.f) {
            // Only reveal a trace of the room through the peripheral band during play.
            glUniform4f(feedbackTint, 0.f, 0.f, 0.f, .06f * danger);
            glBlendFunc(GL_ZERO, GL_ONE_MINUS_SRC_ALPHA);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        const float blue = pullGlow ? .095f * (1.f - danger) : 0.f;
        const float red = .12f * danger;
        const float total = red + blue;
        if (total > 0.f) {
            glUniform4f(feedbackTint, (.55f * red + .055f * blue) / total,
                        (.065f * red + .24f * blue) / total, (.055f * red + .47f * blue) / total, total);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
    }
    void drawScene(const Matrix& viewProjection) {
        // OpenXR interprets RGBA8 as linear light. An sRGB target applies its own transfer
        // encoding; in either case authored sRGB inputs must be decoded before shading.
        // The open stage is neutral slate so white walls and teaching wires keep their silhouettes.
        const bool showingRoom = calibrationPreview && passthroughActive;
        if(showingRoom) glClearColor(0.f,0.f,0.f,0.f);
        else if(lightEnvironment) glClearColor(.095f,.115f,.117f,1.f);
        else glClearColor(.0056f,.0075f,.007f,1.f);
        glDepthMask(GL_TRUE);glClearDepthf(1);glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        // Normal scene surfaces composite over opaque scenery. Only the band can expose the room.
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, showingRoom ? GL_TRUE : GL_FALSE);
        glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LEQUAL);glDisable(GL_BLEND);
        Matrix worldMvp=multiply(viewProjection,worldModel);
        glUseProgram(worldProgram);glUniformMatrix4fv(worldMvpUniform,1,GL_FALSE,worldMvp.data());
        if (!showingRoom) {
            Matrix geometryMvp = worldMvp;
            if (translatedWorldGeometry) {
                for (size_t row = 0; row < 4; ++row) {
                    for (size_t axis = 0; axis < worldGeometryOffset.size(); ++axis)
                        geometryMvp[12 + row] += worldMvp[axis * 4 + row] * worldGeometryOffset[axis];
                }
            }
#ifdef LI4WEI_MATERIAL_REVIEW
            material.begin(finishEye, worldModel, worldMvp, finishOrigin);
#endif
            if (referencePlaneFirst) {
                glBindVertexArray(referenceVao);
#ifdef LI4WEI_MATERIAL_REVIEW
                material.draw(referencePlaneFirst);
#else
                glDrawArrays(GL_TRIANGLES, 0, referencePlaneFirst);
#endif
            }
#ifdef LI4WEI_MATERIAL_REVIEW
            if (translatedWorldGeometry) material.cached(geometryMvp, worldGeometryOffset);
#else
            if (translatedWorldGeometry)
                glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, geometryMvp.data());
#endif
            glBindVertexArray(worldVao);
#ifdef LI4WEI_MATERIAL_REVIEW
            material.draw(worldAnnotationFirst);
            glActiveTexture(GL_TEXTURE0);
            glUseProgram(worldProgram);
            glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, geometryMvp.data());
#else
            glDrawArrays(GL_TRIANGLES, 0, worldAnnotationFirst);
#endif
            if (referenceCount > referencePlaneFirst) {
                if (translatedWorldGeometry)
                    glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, worldMvp.data());
                glBindVertexArray(referenceVao);
                glDrawArrays(GL_TRIANGLES, referencePlaneFirst, referenceCount - referencePlaneFirst);
                if (translatedWorldGeometry)
                    glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, geometryMvp.data());
                glBindVertexArray(worldVao);
            }
            if (worldCount > worldAnnotationFirst)
                glDrawArrays(GL_TRIANGLES, worldAnnotationFirst, worldCount - worldAnnotationFirst);
        }
        if(effectsCount && !showingRoom){
            if(drawingExhibit){
                glUseProgram(exhibitProgram);
                glUniformMatrix4fv(exhibitMvp,1,GL_FALSE,worldMvp.data());
                glUniformMatrix4fv(exhibitMatrix,1,GL_FALSE,exhibitProjection.data());
                glUniform4fv(exhibitCenter,1,exhibitProjection.data()+16);
            } else {
                if (translatedWorldGeometry)
                    glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, worldMvp.data());
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            }
            // Opaque exhibit pieces occlude each other. Gameplay markers only read depth.
            glDepthMask(drawingExhibit?GL_TRUE:GL_FALSE);
            glBindVertexArray(effectsVao);glDrawArrays(GL_TRIANGLES,0,effectsCount);
        }
        if (sandboxCount && !showingRoom) {
            // Keep the demonstration readable even when it opens in front of a nearby wall.
            // Its own geometry still occludes correctly from every physical viewing angle.
            glDepthMask(GL_TRUE);
            glClear(GL_DEPTH_BUFFER_BIT);
            glDisable(GL_BLEND);
            glUseProgram(worldProgram);
            glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, viewProjection.data());
            glBindVertexArray(sandboxVao);
            glDrawArrays(GL_TRIANGLES, 0, sandboxCount);
        }
    }
    void drawBoundary(const Matrix& viewProjection) {
        if (!boundaryCount) return;
        // This boundary is anchored in the room, independent of the level's moving origin.
        glUseProgram(worldProgram);
        glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, viewProjection.data());
        glDisable(GL_DEPTH_TEST);
        glDepthMask(GL_FALSE);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glBindVertexArray(boundaryVao);
        glDrawArrays(GL_TRIANGLES, 0, boundaryCount);
    }
    void drawHandsAndUi(const Matrix& viewProjection) {
        if (hands.indexCount()) {
            // Preserve visible hands over the virtual world or passthrough. UI depth then
            // compares with the tracked hands, independently of the virtual architecture.
            glDepthMask(GL_TRUE);
            glClear(GL_DEPTH_BUFFER_BIT);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glUseProgram(worldProgram);
            glUniformMatrix4fv(worldMvpUniform, 1, GL_FALSE, viewProjection.data());
            glBindVertexArray(handsVao);
            glDrawElements(GL_TRIANGLES, static_cast<GLsizei>(hands.indexCount()), GL_UNSIGNED_SHORT, nullptr);
        }
        if(uiSize.width&&!quads.empty()){
            glUseProgram(uiProgram);
            glUniformMatrix4fv(uiViewProjection, 1, GL_FALSE, viewProjection.data());
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, hudTexture);
            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,uiTexture);glBindVertexArray(uiVao);
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE,GL_ONE_MINUS_SRC_ALPHA);glDepthMask(GL_FALSE);
            if (!hands.indexCount()) glDisable(GL_DEPTH_TEST);
            glDrawArraysInstanced(GL_TRIANGLES, 0, 6, static_cast<GLsizei>(quads.size() / uiQuadStride));
        }
    }
    void drawEye(size_t eye,uint32_t imageIndex){
        auto& target=swapchains[eye];
        const GLuint output = target.framebuffers[imageIndex];
        glBindFramebuffer(GL_FRAMEBUFFER, msaaFramebuffer ? msaaFramebuffer : output);
        glViewport(0,0,target.width,target.height);glDisable(GL_SCISSOR_TEST);glDisable(GL_CULL_FACE);
        const Matrix viewProjection = multiply(projection(views[eye].fov), inversePose(views[eye].pose));
#if defined(SIXTH_FACE_XR)
        // Both eyes see the same SurfaceTexture update, time and shadow map.
        const auto& p = views[eye].pose.position;
        six::Frame v{};
        v.vp = multiply(viewProjection, cinema.model);
        v.eye = six::point(six::inverseRigid(cinema.model), {p.x, p.y, p.z});
        v.movie = cinema.texture;
        v.videoUV = cinema.uv;
        v.sec = reviewValues[0];
        v.orbit = reviewValues[1];
        v.elevation = reviewValues[2];
        v.level = int(reviewValues[3]);
        v.simple = reviewValues[4] > .5f;
        v.paused = reviewValues[5] > .5f;
        v.controls = reviewValues[6] > .5f;
        v.hand = reviewValues[7] > .5f;
        v.notice = int(reviewValues[8]);
        if (cinema.ready) director.draw(v);
        else cinema.draw(viewProjection);
#else
#ifdef LI4WEI_MATERIAL_REVIEW
        const auto& p = views[eye].pose.position;
        finishEye = {p.x, p.y, p.z};
#endif
        if (cinema.active()) cinema.draw(viewProjection);
        else drawScene(viewProjection);
#endif
        // Keep the normal boundary/UI order except while fading, when warnings must stay visible.
        const bool fading = sceneFade > 0.f;
        if (!fading) drawBoundary(viewProjection);
        if (!cinema.active()) drawHandsAndUi(viewProjection);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        if (fading) {
            glBindVertexArray(0);
            glDisable(GL_DEPTH_TEST);
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glUseProgram(feedbackProgram);
            glUniform1f(feedbackFade, sceneFade);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glUniform1f(feedbackFade, 0.f);
            drawBoundary(viewProjection);
        }
        drawFeedback(views[eye].fov);
        glDepthMask(GL_TRUE);glBindVertexArray(0);
        const GLenum depth = GL_DEPTH_ATTACHMENT;
        glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &depth);
        if (msaaFramebuffer) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFramebuffer);
            glBlitFramebuffer(0, 0, target.width, target.height, 0, 0, target.width, target.height,
                              GL_COLOR_BUFFER_BIT, GL_NEAREST);
            const GLenum color = GL_COLOR_ATTACHMENT0;
            glInvalidateFramebuffer(GL_READ_FRAMEBUFFER, 1, &color);
            // Submit a draw to the acquired image. Some OpenXR compositors do not see
            // a blit directly into their shared texture, even when local readback succeeds.
            glBindFramebuffer(GL_FRAMEBUFFER, output);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_BLEND);
            glUseProgram(presentProgram);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, resolvedEye);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        // Unbinding finishes the implicit resolve on tile-based GPUs before OpenXR takes the image.
        glBindFramebuffer(GL_FRAMEBUFFER,0);
    }
    void render(){
        XrFrameWaitInfo wait{XR_TYPE_FRAME_WAIT_INFO};XrFrameState timing{XR_TYPE_FRAME_STATE};XR_CHECK(xrWaitFrame(session,&wait,&timing));
        XrFrameBeginInfo begin{XR_TYPE_FRAME_BEGIN_INFO};XR_CHECK(xrBeginFrame(session,&begin));
        std::array<XrCompositionLayerProjectionView, stereoEyeCount> projectionViews{};
        XrCompositionLayerProjection layer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};layer.space=space;
        bool rendered=false;
        float bridgeMs = 0;
        if(timing.shouldRender){
            XrViewLocateInfo locate{XR_TYPE_VIEW_LOCATE_INFO};locate.viewConfigurationType=XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;locate.displayTime=timing.predictedDisplayTime;locate.space=space;
            XrViewState viewState{XR_TYPE_VIEW_STATE};uint32_t count=0;
            XR_CHECK(xrLocateViews(session,&locate,&viewState,views.size(),&count,views.data()));
            const auto valid=XR_VIEW_STATE_POSITION_VALID_BIT|XR_VIEW_STATE_ORIENTATION_VALID_BIT;
            if((viewState.viewStateFlags&valid)==valid&&count==views.size()){
                const auto bridgeStart = FrameClock::now();
                updateBridge(timing.predictedDisplayTime);
                bridgeMs = std::chrono::duration<float, std::milli>(FrameClock::now() - bridgeStart).count();
                for (size_t eye = 0; eye < stereoEyeCount; ++eye) {
                    auto& target=swapchains[eye];uint32_t index=0;XrSwapchainImageAcquireInfo acquire{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};XR_CHECK(xrAcquireSwapchainImage(target.handle,&acquire,&index));
                    XrSwapchainImageWaitInfo waitImage{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};waitImage.timeout=XR_INFINITE_DURATION;XR_CHECK(xrWaitSwapchainImage(target.handle,&waitImage));
                    drawEye(eye,index);
                    auto& view=projectionViews[eye];view.pose=views[eye].pose;view.fov=views[eye].fov;
                    view.type = XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW;
                    view.subImage.swapchain=target.handle;view.subImage.imageRect={{0,0},{target.width,target.height}};
                }
                // Submit both eye command streams before handing either image back.
                glFlush();
                const XrSwapchainImageReleaseInfo release{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
                for (const auto& target : swapchains) XR_CHECK(xrReleaseSwapchainImage(target.handle, &release));
                layer.viewCount=projectionViews.size();layer.views=projectionViews.data();rendered=true;
            }
        }
        if (!rendered) {
            setInputFocus(false);
            previousTime = 0;
            passthroughActive = passthrough.setVisible(false);
        }
        auto underlay = passthrough.composition();
        const XrCompositionLayerBaseHeader* layers[2]{};
        uint32_t layerCount = 0;
        if (rendered && passthroughActive) {
            layers[layerCount++] = reinterpret_cast<const XrCompositionLayerBaseHeader*>(&underlay);
            layer.layerFlags |= XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
        }
        if (rendered) layers[layerCount++] = reinterpret_cast<const XrCompositionLayerBaseHeader*>(&layer);
        XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO};end.displayTime=timing.predictedDisplayTime;
        end.environmentBlendMode = passthroughActive && alphaBlendSupported ? XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND : XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
        end.layerCount = layerCount;
        end.layers = rendered ? layers : nullptr;
        const XrResult submitted = xrEndFrame(session, &end);
        if (passthroughActive && alphaBlendSupported && submitted == XR_ERROR_ENVIRONMENT_BLEND_MODE_UNSUPPORTED) {
            alphaBlendSupported = false;
            passthroughActive = false;
        } else if (passthroughActive && (submitted == XR_ERROR_LAYER_INVALID || submitted == XR_ERROR_LAYER_LIMIT_EXCEEDED)) {
            // Leave the next frame fully opaque if the compositor rejects the optional underlay.
            INFO("Compositor rejected boundary passthrough (%d)", submitted);
            passthrough.disable();
            passthroughActive = false;
        } else {
            check(submitted, "xrEndFrame");
        }
        if (rendered && xrInputFocused && submitted == XR_SUCCESS)
            frameStats.record(FrameClock::now(), bridgeMs, timing.predictedDisplayPeriod);
        else
            frameStats.reset();
        if (++frames == 1 || frames % frameStatsInterval == 0) {
            INFO("Frame submitted=%llu rendered=%d state=%d worldVertices=%d effectsVertices=%d "
                 "quads=%zu atlasUploads=%llu GLerror=0x%x handVertices=%zu worldUploads=%llu referenceUploads=%llu hudUploads=%llu atlasPatches=%llu",
                 static_cast<unsigned long long>(frames), rendered, state, worldCount + referenceCount,
                 effectsCount, quads.size() / uiQuadStride, static_cast<unsigned long long>(textureUploads),
                 glGetError(), hands.vertexCount(), static_cast<unsigned long long>(worldUploads),
                 static_cast<unsigned long long>(referenceUploads), static_cast<unsigned long long>(hudUploads),
                 static_cast<unsigned long long>(atlasPatches));
        }
    }
    void close(){
        if(session&&running){xrRequestExitSession(session);running=false;}
#ifdef LI4WEI_ROOM_SCAN
        sensing.reset();
#endif
        passthrough.close();
        input.close();
        if(display!=EGL_NO_DISPLAY&&context!=EGL_NO_CONTEXT){
            if (cinema.texture) {
                // Release the decoder's SurfaceTexture while its EGL context and texture still exist.
                env->CallVoidMethod(bridge, cinemaTextureMethod, static_cast<jint>(0));
                if (env->ExceptionCheck()) {
                    env->ExceptionDescribe();
                    env->ExceptionClear();
                }
                cinema.close();
            }
#if defined(SIXTH_FACE_XR)
            director.close();
#elif defined(LI4WEI_MATERIAL_REVIEW)
            material.close();
#endif
            deleteEyeFramebuffers();
            if(boundaryVbo)glDeleteBuffers(1, &boundaryVbo);
            if(boundaryVao)glDeleteVertexArrays(1, &boundaryVao);
            if(handsVbo)glDeleteBuffers(1, &handsVbo);
            if(handsEbo)glDeleteBuffers(1, &handsEbo);
            if(handsVao)glDeleteVertexArrays(1, &handsVao);
            if(worldVbo)glDeleteBuffers(1,&worldVbo);if(uiVbo)glDeleteBuffers(1,&uiVbo);
            glDeleteBuffers(1, &referenceVbo);
            glDeleteVertexArrays(1, &referenceVao);
            glDeleteBuffers(1, &sandboxVbo);
            glDeleteVertexArrays(1, &sandboxVao);
            if(effectsVbo)glDeleteBuffers(1,&effectsVbo);
            if(worldVao)glDeleteVertexArrays(1,&worldVao);if(uiVao)glDeleteVertexArrays(1,&uiVao);
            if(effectsVao)glDeleteVertexArrays(1,&effectsVao);
            if(exhibitProgram)glDeleteProgram(exhibitProgram);
            if(presentProgram)glDeleteProgram(presentProgram);
            if(feedbackProgram)glDeleteProgram(feedbackProgram);
            if(uiTexture)glDeleteTextures(1,&uiTexture);if(worldProgram)glDeleteProgram(worldProgram);if(uiProgram)glDeleteProgram(uiProgram);
            if (hudTexture) glDeleteTextures(1, &hudTexture);
        }
        for(auto& target:swapchains)if(target.handle)xrDestroySwapchain(target.handle);
        if(headSpace)xrDestroySpace(headSpace);if(space)xrDestroySpace(space);
        if(session)xrDestroySession(session);if(instance)xrDestroyInstance(instance);
        if(display!=EGL_NO_DISPLAY){eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);if(surface!=EGL_NO_SURFACE)eglDestroySurface(display,surface);if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context);eglTerminate(display);}
        if (env) {
            for (const auto sample : inputArrays) if (sample) env->DeleteGlobalRef(sample);
            if (bridge) env->DeleteGlobalRef(bridge);
            app->activity->vm->DetachCurrentThread();
        }
    }
};
} // namespace

void android_main(android_app* app){
    app_dummy();
    Game game(app);
#ifdef SIXTH_FACE_XR
    app->userData = &game;
    app->onInputEvent = Game::keyEvent;
#endif
    try{
        // NativeActivity creates a normal Android lifecycle host; OpenXR owns the immersive views.
        while(!app->window&&!app->destroyRequested){
            android_poll_source* source=nullptr;int events=0;
            if(ALooper_pollOnce(-1,nullptr,&events,reinterpret_cast<void**>(&source))>=0&&source)source->process(app,source);
        }
        if(!app->destroyRequested)game.initialize();
        while(!app->destroyRequested&&!game.quit){
            android_poll_source* source=nullptr;int events=0;
            while(ALooper_pollOnce(game.running?0:50,nullptr,&events,reinterpret_cast<void**>(&source))>=0){
                if(source)source->process(app,source);
                if(app->destroyRequested)break;
                if(!game.running)break;
            }
            if(app->destroyRequested)break;
            game.events();if(game.running)game.render();
        }
    }catch(const std::exception& error){ERROR("Fatal native OpenXR error: %s",error.what());ANativeActivity_finish(app->activity);}
    game.close();INFO("Native OpenXR resources closed");
}

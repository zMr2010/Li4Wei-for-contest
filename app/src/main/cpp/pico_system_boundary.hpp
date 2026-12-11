#pragma once

#include <openxr/openxr.h>
#include <android/log.h>
#include <cmath>
#include <vector>

// PICO Native SDK 3.0, XR_PICO_virtual_boundary. The Khronos-only headers used
// by the application omit these vendor types. Neither API modifies the guardian.
// https://lf3-static.bytednsdoc.com/obj/eden-cn/sliheh7phbozbps/NativeSDK/3.0.0/NativeSdkSpec.html#XR_PICO_virtual_boundary
class PicoSystemBoundary {
    struct BoundaryInfo {
        XrStructureType type;
        const void* next;
        XrSpace baseSpace;
        int32_t edgeType;
    };
    struct BoundaryStatus {
        XrStructureType type;
        void* next;
        XrBool32 isReady, isEnabled, isVisible;
    };
    using GetStatus = XrResult (XRAPI_PTR *)(XrSession, BoundaryStatus*);
    using GetGeometry = XrResult (XRAPI_PTR *)(XrSession, const BoundaryInfo*, uint32_t, uint32_t*, XrVector3f*);
    GetStatus status = nullptr;
    GetGeometry geometry = nullptr;
    int lastResult = 0;
    bool reported = false;

    std::vector<float> read(XrSession session, XrSpace space, XrResult& result) const {
        if (!geometry || !status) return {};
        BoundaryStatus state{static_cast<XrStructureType>(1010001002)};
        result = status(session, &state);
        if (result != XR_SUCCESS || !state.isReady || !state.isEnabled) return {};
        const BoundaryInfo info{static_cast<XrStructureType>(1010001001), nullptr, space, 0}; // OUTER_CONTOUR
        uint32_t count = 0;
        result = geometry(session, &info, 0, &count, nullptr);
        if (result != XR_SUCCESS || count < 3 || count > 2048) return {};
        std::vector<XrVector3f> points(count);
        result = geometry(session, &info, count, &count, points.data());
        if (result != XR_SUCCESS || count < 3 || count > points.size()) return {};
        std::vector<float> xyz;
        xyz.reserve(count * 3);
        for (uint32_t i = 0; i < count; ++i) {
            const auto& p = points[i];
            if (!std::isfinite(p.x) || !std::isfinite(p.y) || !std::isfinite(p.z)) return {};
            xyz.insert(xyz.end(), {p.x, p.y, p.z});
        }
        return xyz;
    }

public:
    static constexpr const char* extension = "XR_PICO_virtual_boundary";
    std::vector<float> snapshot;

    void initialize(XrInstance instance) {
        xrGetInstanceProcAddr(instance, "xrGetVirtualBoundaryStatusPICO", reinterpret_cast<PFN_xrVoidFunction*>(&status));
        xrGetInstanceProcAddr(instance, "xrGetVirtualBoundaryGeometryPICO", reinterpret_cast<PFN_xrVoidFunction*>(&geometry));
        __android_log_print(ANDROID_LOG_INFO, "FourthwardXR", "PICO system boundary functions available=%d", status && geometry);
    }

    bool refresh(XrSession session, XrSpace space, bool force) {
        XrResult result = XR_ERROR_FUNCTION_UNSUPPORTED;
        auto current = read(session, space, result);
        bool changed = current != snapshot;
        if (!reported || changed || result != lastResult) {
            __android_log_print(ANDROID_LOG_INFO, "FourthwardXR", "PICO system boundary result=%d outerContourPoints=%zu",
                                result, current.size() / 3);
            lastResult = result;
            reported = true;
        }
        snapshot.swap(current);
        return force || changed;
    }
};

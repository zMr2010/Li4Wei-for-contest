#pragma once

#include <android/log.h>
#include <openxr/openxr.h>

// Optional compositor underlay. Camera pixels never enter application memory.
class PlayAreaPassthrough {
public:
    void initialize(XrInstance instance, XrSystemId system, XrSession session, uint32_t extensionVersion) {
        XrSystemPassthroughPropertiesFB capability{XR_TYPE_SYSTEM_PASSTHROUGH_PROPERTIES_FB};
        XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES, &capability};
        if (XR_FAILED(xrGetSystemProperties(instance, system, &properties)) || !capability.supportsPassthrough) return;
        if (!load(instance, "xrCreatePassthroughFB", create) ||
            !load(instance, "xrDestroyPassthroughFB", destroy) ||
            !load(instance, "xrCreatePassthroughLayerFB", createLayer) ||
            !load(instance, "xrDestroyPassthroughLayerFB", destroyLayer) ||
            !load(instance, "xrPassthroughLayerSetStyleFB", setStyle) ||
            !load(instance, "xrPassthroughLayerResumeFB", resumeLayer) ||
            !load(instance, "xrPassthroughStartFB", start) ||
            !load(instance, "xrPassthroughPauseFB", pause)) return;
        owner = session;
        supportsColorAdjustments = extensionVersion >= 2;
    }

    bool setVisible(bool requested) {
        if (!owner || suspended || requested == visible) return visible;
        if (requested) {
            if (!handle) {
                XrPassthroughCreateInfoFB info{XR_TYPE_PASSTHROUGH_CREATE_INFO_FB};
                if (!ok(create(owner, &info, &handle), "create")) return false;
            }
            if (!ok(start(handle), "start")) return false;
            XrPassthroughLayerCreateInfoFB layerInfo{XR_TYPE_PASSTHROUGH_LAYER_CREATE_INFO_FB};
            layerInfo.passthrough = handle;
            layerInfo.purpose = XR_PASSTHROUGH_LAYER_PURPOSE_RECONSTRUCTION_FB;
            if (!ok(createLayer(owner, &layerInfo, &layer), "create layer")) return false;
            XrPassthroughBrightnessContrastSaturationFB colors{XR_TYPE_PASSTHROUGH_BRIGHTNESS_CONTRAST_SATURATION_FB};
            colors.contrast = colors.saturation = 1.f;
            XrPassthroughStyleFB style{XR_TYPE_PASSTHROUGH_STYLE_FB};
            style.next = supportsColorAdjustments ? &colors : nullptr;
            style.textureOpacityFactor = 1.f;
            XrResult styled = setStyle(layer, &style);
            if (styled == XR_ERROR_FEATURE_UNSUPPORTED && style.next) {
                style.next = nullptr;
                styled = setStyle(layer, &style);
            }
            // Styling is optional; the default reconstruction has unit opacity.
            if (styled != XR_ERROR_FEATURE_UNSUPPORTED && !ok(styled, "set style")) return false;
            if (!ok(resumeLayer(layer), "resume layer")) return false;
        } else {
            if (!ok(destroyLayer(layer), "destroy layer")) return false;
            layer = XR_NULL_HANDLE;
            if (!ok(pause(handle), "pause")) return false;
        }
        visible = requested;
        __android_log_print(ANDROID_LOG_INFO, "FourthwardXR", "Boundary passthrough visible=%d", visible);
        return visible;
    }

    void stateChanged(XrPassthroughStateChangedFlagsFB flags) {
        if (flags & XR_PASSTHROUGH_STATE_CHANGED_NON_RECOVERABLE_ERROR_BIT_FB) {
            disable();
        } else if (flags & XR_PASSTHROUGH_STATE_CHANGED_REINIT_REQUIRED_BIT_FB) {
            close();
        } else if (flags & XR_PASSTHROUGH_STATE_CHANGED_RECOVERABLE_ERROR_BIT_FB) {
            setVisible(false);
            suspended = true;
        } else if (flags & XR_PASSTHROUGH_STATE_CHANGED_RESTORED_ERROR_BIT_FB) {
            suspended = false;
        }
    }

    XrCompositionLayerPassthroughFB composition() const {
        XrCompositionLayerPassthroughFB result{XR_TYPE_COMPOSITION_LAYER_PASSTHROUGH_FB};
        result.flags = XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
        result.layerHandle = layer;
        return result;
    }

    void disable() {
        close();
        owner = XR_NULL_HANDLE;
    }

    void close() {
        if (layer) destroyLayer(layer);
        if (handle) destroy(handle);
        layer = XR_NULL_HANDLE;
        handle = XR_NULL_HANDLE;
        visible = false;
        suspended = false;
    }

private:
    template<typename Fn> static bool load(XrInstance instance, const char* name, Fn& fn) {
        return XR_SUCCEEDED(xrGetInstanceProcAddr(instance, name,
            reinterpret_cast<PFN_xrVoidFunction*>(&fn))) && fn;
    }
    bool ok(XrResult result, const char* operation) {
        if (XR_SUCCEEDED(result)) return true;
        __android_log_print(ANDROID_LOG_WARN, "FourthwardXR",
            "Boundary passthrough %s unavailable (%d), using warning overlay", operation, result);
        disable();
        return false;
    }
    PFN_xrCreatePassthroughFB create = nullptr;
    PFN_xrDestroyPassthroughFB destroy = nullptr;
    PFN_xrCreatePassthroughLayerFB createLayer = nullptr;
    PFN_xrDestroyPassthroughLayerFB destroyLayer = nullptr;
    PFN_xrPassthroughLayerSetStyleFB setStyle = nullptr;
    PFN_xrPassthroughLayerResumeFB resumeLayer = nullptr;
    PFN_xrPassthroughStartFB start = nullptr;
    PFN_xrPassthroughPauseFB pause = nullptr;
    XrSession owner = XR_NULL_HANDLE;
    XrPassthroughFB handle = XR_NULL_HANDLE;
    XrPassthroughLayerFB layer = XR_NULL_HANDLE;
    bool visible = false, suspended = false, supportsColorAdjustments = false;
};

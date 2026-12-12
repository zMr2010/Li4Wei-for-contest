package com.fourthward.game.vr

import android.graphics.Bitmap
import androidx.annotation.Keep

/** JNI-owned rendering input. Null buffers retain the previous GPU mesh/texture. */
@Keep
class VrRenderFrame(
    /** Non-indexed triangles: x,y,z,r,g,b,a for every vertex, in OpenXR world coordinates. */
    @JvmField val worldVertices: FloatArray? = null,
    /** Canvas ARGB8888 atlas; native blending must account for Android premultiplied alpha. */
    @JvmField val uiBitmap: Bitmap? = null,
    /** Foreground quads: model (16), UV bounds (4), opacity (1). Negative U selects the HUD texture.
     * Model Z-axis W is 0 for a normal quad or 1 + progress for a procedural ring. */
    @JvmField val uiQuads: FloatArray = floatArrayOf(),
    /** Independent triangle stream. Empty clears it, null retains the GPU buffer. */
    @JvmField val effectsVertices: FloatArray? = null,
    /** Maps the world, references and effects into XR tracking space. Null selects identity. */
    @JvmField val worldModel: FloatArray? = null,
    /** Level-space offset for retained world triangles after translating within the same slice. */
    @JvmField val worldGeometryOffset: FloatArray? = null,
    /** Independent floor/plane triangles so tracked walking does not upload the world again. */
    @JvmField val referenceVertices: FloatArray? = null,
    @JvmField val referencePlaneFirstVertex: Int = 0,
    @JvmField val worldAnnotationFirstVertex: Int = (worldVertices?.size ?: 0) / 7,
    /** For the opaque welcome exhibit, effectsVertices stores W in its alpha lane.
     * The 4D matrix and center/focal vector are shared by both eye draws. */
    @JvmField val exhibitProjection: FloatArray? = null,
    @JvmField val lightEnvironment: Boolean = true,
    @JvmField val pullGlow: Boolean = false,
    @JvmField val boundaryVertices: FloatArray? = null,
    @JvmField val physicalWarning: Float = 0f,
    @JvmField val calibrationPreview: Boolean = false,
    @JvmField val controllerPulseMs: Int = 0,
    /** Frequently changing angle and tutorial cards, at their original texel density. */
    @JvmField val hudBitmap: Bitmap? = null,
    @JvmField val showTrackedHands: Boolean = false,
    /** Opaque teaching model in tracking space. Null retains the mesh and empty clears it. */
    @JvmField val sandboxVertices: FloatArray? = null,
)

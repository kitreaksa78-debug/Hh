package com.phnompenh.drive.engine

/**
 * Bridge to the C++ NDK library (libphnompenh_native.so) for high-speed GLB character
 * animation (swimming, walking, running, driving) and vehicle suspension dynamics.
 * Falls back cleanly on desktop JVM unit tests where the Android .so is not present.
 */
object NativeEngine {
    val available: Boolean = try {
        System.loadLibrary("phnompenh_native")
        true
    } catch (_: Throwable) {
        false
    }

    external fun animateGlbPersonNative(
        srcVerts: FloatArray,
        srcIndices: IntArray,
        vertCount: Int,
        idxCount: Int,
        rootMat: FloatArray,
        state: Int,
        phase: Float,
        speed: Float,
        outVerts: FloatArray,
        outIndices: IntArray,
        baseVert: Int,
        outVertFloatOffset: Int,
        outIdxOffset: Int
    )

    external fun computeVehicleDynamicsNative(
        speed: Float,
        steer: Float,
        throttle: Float,
        brake: Float,
        timeSeconds: Float,
        isMoto: Boolean,
        slopePitch: Float,
        outRollPitchBob: FloatArray
    )
}

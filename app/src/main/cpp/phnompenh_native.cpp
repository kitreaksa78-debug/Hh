#include <jni.h>
#include <cmath>
#include <algorithm>

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr int STATE_IDLE  = 0;
constexpr int STATE_WALK  = 1;
constexpr int STATE_RUN   = 2;
constexpr int STATE_JUMP  = 3;
constexpr int STATE_DRIVE = 4;
constexpr int STATE_SWIM  = 5;
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_phnompenh_drive_engine_NativeEngine_animateGlbPersonNative(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray jSrcVerts,
    jintArray jSrcIdx,
    jint vertCount,
    jint idxCount,
    jfloatArray jRootMat,
    jint state,
    jfloat phase,
    jfloat speed,
    jfloatArray jOutVerts,
    jintArray jOutIdx,
    jint baseVert,
    jint outVertFloatOffset,
    jint outIdxOffset
) {
    if (vertCount <= 0 || idxCount <= 0) return;

    jfloat* sv = env->GetFloatArrayElements(jSrcVerts, nullptr);
    jint* si = env->GetIntArrayElements(jSrcIdx, nullptr);
    jfloat* rm = env->GetFloatArrayElements(jRootMat, nullptr);
    jfloat* ov = env->GetFloatArrayElements(jOutVerts, nullptr);
    jint* oi = env->GetIntArrayElements(jOutIdx, nullptr);

    if (!sv || !si || !rm || !ov || !oi) {
        if (sv) env->ReleaseFloatArrayElements(jSrcVerts, sv, JNI_ABORT);
        if (si) env->ReleaseIntArrayElements(jSrcIdx, si, JNI_ABORT);
        if (rm) env->ReleaseFloatArrayElements(jRootMat, rm, JNI_ABORT);
        if (ov) env->ReleaseFloatArrayElements(jOutVerts, ov, JNI_ABORT);
        if (oi) env->ReleaseIntArrayElements(jOutIdx, oi, JNI_ABORT);
        return;
    }

    const bool isSwim = (state == STATE_SWIM);
    const bool isDrive = (state == STATE_DRIVE);
    const bool isRun = (state == STATE_RUN);
    const bool isWalk = (state == STATE_WALK);
    const bool isJump = (state == STATE_JUMP);

    const float amp = isRun ? 0.68f : (isWalk ? 0.44f : (isSwim ? 0.56f : (isJump ? 0.30f : 0.03f)));
    const float swing = std::sin(phase) * amp;
    const float bob = (isWalk || isRun)
        ? std::abs(std::sin(phase)) * (isRun ? 0.055f : 0.028f)
        : (isSwim ? std::sin(phase * 1.3f) * 0.035f : std::sin(phase * 0.8f) * 0.008f);
    const float torsoLean = isRun ? 0.16f : (isWalk ? 0.06f : 0.0f);
    const bool activeSwim = isSwim && (std::abs(speed) > 0.25f);

    float maxArmSpan = 0.0f;
    for (int vi = 0; vi < vertCount; ++vi) {
        const int o = vi * 15;
        const float y = sv[o + 1];
        if (y >= 1.15f && y <= 1.54f) {
            maxArmSpan = std::max(maxArmSpan, std::abs(sv[o]));
        }
    }
    const bool isTPose = (maxArmSpan > 0.40f);

    for (int vi = 0; vi < vertCount; ++vi) {
        const int o = vi * 15;
        float lx = sv[o];
        float ly = sv[o + 1];
        float lz = sv[o + 2];
        float nx = sv[o + 3];
        float ny = sv[o + 4];
        float nz = sv[o + 5];

        if (isTPose && ly >= 1.16f && ly <= 1.54f && std::abs(lx) > 0.16f) {
            const float armSide = (lx >= 0.0f) ? 1.0f : -1.0f;
            const float armW = std::min(1.0f, (std::abs(lx) - 0.16f) / 0.10f);
            const float sx = armSide * 0.17f;
            const float sy = 1.38f;
            const float dx = lx - sx;
            const float dy = ly - sy;
            const float downAng = -1.32f * armSide * armW;
            const float cd = std::cos(downAng), sd = std::sin(downAng);
            lx = sx + dx * cd - dy * sd;
            ly = sy + dx * sd + dy * cd;
            const float rnx = nx * cd - ny * sd;
            const float rny = nx * sd + ny * cd;
            nx = rnx;
            ny = rny;
        }

        if (isDrive) {
            if (ly < 0.86f) {
                const float thighW = std::min(1.0f, (0.86f - ly) / 0.14f);
                const float dy = ly - 0.86f;
                const float hipAng = 1.18f * thighW;
                const float ch = std::cos(hipAng), sh = std::sin(hipAng);
                float nz2 = lz * ch - dy * sh;
                float ny2 = 0.86f + (lz * sh + dy * ch);
                // Straddle seat/tank cleanly
                lx += (lx >= 0.0f ? 0.09f : -0.09f) * thighW;
                if (ly < 0.46f) {
                    const float kneeW = std::min(1.0f, (0.46f - ly) / 0.10f);
                    const float kAng = -1.28f * kneeW;
                    const float ck = std::cos(kAng), sk = std::sin(kAng);
                    const float kdz = nz2 - 0.36f, kdy = ny2 - 0.72f;
                    nz2 = 0.36f + (kdz * ck - kdy * sk);
                    ny2 = 0.72f + (kdz * sk + kdy * ck);
                }
                lz = nz2;
                ly = ny2 - 0.42f;
            } else {
                if (ly >= 0.86f && ly <= 1.44f && std::abs(lx) > 0.14f) {
                    const float armW = std::min(1.0f, (std::abs(lx) - 0.14f) / 0.10f);
                    const float dy = ly - 1.38f;
                    const float armAng = 0.92f * armW;
                    const float ca = std::cos(armAng), sa = std::sin(armAng);
                    const float nz2 = lz * ca - dy * sa;
                    const float ny2 = 1.38f + (lz * sa + dy * ca);
                    lz = nz2;
                    ly = ny2;
                }
                ly -= 0.42f;
            }
        } else if (isSwim) {
            if (activeSwim) {
                // Freestyle horizontal swimming: alternating flutter kick & overhead arm crawl
                if (ly < 0.84f) {
                    const float kick = std::sin(phase * 2.4f + (lx >= 0.0f ? 0.0f : kPi)) * 0.36f;
                    const float dy = ly - 0.84f;
                    const float c = std::cos(kick), s = std::sin(kick);
                    const float nz2 = lz * c - dy * s;
                    const float ny2 = lz * s + dy * c;
                    lz = nz2; ly = 0.84f + ny2;
                    const float nnz = nz * c - ny * s;
                    const float nny = nz * s + ny * c;
                    nz = nnz; ny = nny;
                } else if (ly >= 0.88f && ly <= 1.46f && std::abs(lx) > 0.20f) {
                    const float strokePhase = phase * 1.35f + (lx >= 0.0f ? 0.0f : kPi);
                    const float ang = std::sin(strokePhase) * 1.35f;
                    const float armW = std::min(1.0f, (std::abs(lx) - 0.20f) / 0.12f);
                    const float dy = ly - 1.38f;
                    const float c = std::cos(ang * armW), s = std::sin(ang * armW);
                    const float nz2 = lz * c - dy * s;
                    const float ny2 = lz * s + dy * c;
                    lz = nz2; ly = 1.38f + ny2;
                    const float nnz = nz * c - ny * s;
                    const float nny = nz * s + ny * c;
                    nz = nnz; ny = nny;
                }
                // Subtle body roll for freestyle breathing
                const float rollAng = std::sin(phase * 1.35f) * 0.22f;
                const float cr = std::cos(rollAng), sr = std::sin(rollAng);
                const float rx = lx * cr - lz * sr;
                const float rz = lx * sr + lz * cr;
                lx = rx; lz = rz;
                // Pitch horizontal at water surface (y ~ 0.0)
                const float py = ly - 0.85f;
                const float pitch = 1.40f;
                const float cp = std::cos(pitch), sp = std::sin(pitch);
                const float ry = py * cp - lz * sp;
                const float rz2 = py * sp + lz * cp;
                ly = 0.22f + ry + bob;
                lz = rz2;
                const float rny = ny * cp - nz * sp;
                const float rnz = ny * sp + nz * cp;
                ny = rny; nz = rnz;
            } else {
                // Treading water upright: keep head & shoulders above water surface
                if (ly < 0.84f) {
                    const float kick = std::sin(phase * 1.8f + (lx >= 0.0f ? 0.0f : kPi)) * 0.28f;
                    const float dy = ly - 0.84f;
                    const float c = std::cos(kick), s = std::sin(kick);
                    lz = lz * c - dy * s;
                    ly = 0.84f + (lz * s + dy * c);
                } else if (ly >= 0.88f && ly <= 1.44f && std::abs(lx) > 0.22f) {
                    const float scull = std::sin(phase * 1.6f + (lx >= 0.0f ? 0.0f : kPi)) * 0.45f;
                    const float dy = ly - 1.38f;
                    const float c = std::cos(scull), s = std::sin(scull);
                    lz = lz * c - dy * s;
                    ly = 1.38f + (lz * s + dy * c);
                }
                ly = ly - 0.92f + bob;
            }
        } else {
            // Upright WALK / RUN / JUMP / IDLE
            if (ly < 0.84f) {
                const float legSign = (lx >= 0.0f) ? 1.0f : -1.0f;
                const float hipAng = swing * legSign;
                const float hipW = std::min(1.0f, (0.84f - ly) / 0.18f);
                const float ang = hipAng * hipW;
                const float dy = ly - 0.84f;
                const float c = std::cos(ang), s = std::sin(ang);
                const float nz2 = lz * c - dy * s;
                const float ny2 = lz * s + dy * c;
                lz = nz2; ly = 0.84f + ny2;
                const float nnz = nz * c - ny * s;
                const float nny = nz * s + ny * c;
                nz = nnz; ny = nny;
                if (ly < 0.44f && (isWalk || isRun)) {
                    const float kneeBend = std::max(0.0f, -hipAng) * 0.55f;
                    const float kdy = ly - 0.44f;
                    const float kc = std::cos(kneeBend), ks = std::sin(kneeBend);
                    const float knz = lz * kc - kdy * ks;
                    const float kny = lz * ks + kdy * kc;
                    lz = knz; ly = 0.44f + kny;
                }
            } else if (ly >= 0.86f && ly <= 1.44f && std::abs(lx) > 0.22f) {
                const float armSign = (lx >= 0.0f) ? -1.0f : 1.0f;
                const float armW = std::min(1.0f, (std::abs(lx) - 0.22f) / 0.12f);
                const float ang = swing * 0.78f * armSign * armW;
                const float dy = ly - 1.38f;
                const float c = std::cos(ang), s = std::sin(ang);
                const float nz2 = lz * c - dy * s;
                const float ny2 = lz * s + dy * c;
                lz = nz2; ly = 1.38f + ny2;
                const float nnz = nz * c - ny * s;
                const float nny = nz * s + ny * c;
                nz = nnz; ny = nny;
            }
            if (torsoLean > 0.001f && ly > 0.84f) {
                const float dy = ly - 0.84f;
                const float c = std::cos(torsoLean), s = std::sin(torsoLean);
                const float nz2 = lz * c - dy * s;
                const float ny2 = lz * s + dy * c;
                lz = nz2; ly = 0.84f + ny2;
            }
            ly += bob;
        }

        const float wx = rm[0] * lx + rm[4] * ly + rm[8]  * lz + rm[12];
        const float wy = rm[1] * lx + rm[5] * ly + rm[9]  * lz + rm[13];
        const float wz = rm[2] * lx + rm[6] * ly + rm[10] * lz + rm[14];

        float wnx = rm[0] * nx + rm[4] * ny + rm[8]  * nz;
        float wny = rm[1] * nx + rm[5] * ny + rm[9]  * nz;
        float wnz = rm[2] * nx + rm[6] * ny + rm[10] * nz;
        const float nLen = std::sqrt(wnx * wnx + wny * wny + wnz * wnz);
        if (nLen > 1e-5f) {
            const float inv = 1.0f / nLen;
            wnx *= inv; wny *= inv; wnz *= inv;
        }

        const int dst = outVertFloatOffset + vi * 15;
        ov[dst]      = wx;
        ov[dst + 1]  = wy;
        ov[dst + 2]  = wz;
        ov[dst + 3]  = wnx;
        ov[dst + 4]  = wny;
        ov[dst + 5]  = wnz;
        ov[dst + 6]  = sv[o + 6];
        ov[dst + 7]  = sv[o + 7];
        ov[dst + 8]  = sv[o + 8];
        ov[dst + 9]  = sv[o + 9];
        ov[dst + 10] = sv[o + 10];
        ov[dst + 11] = sv[o + 11];
        ov[dst + 12] = sv[o + 12];
        ov[dst + 13] = sv[o + 13];
        ov[dst + 14] = sv[o + 14];
    }

    for (int i = 0; i < idxCount; ++i) {
        oi[outIdxOffset + i] = baseVert + si[i];
    }

    env->ReleaseFloatArrayElements(jSrcVerts, sv, JNI_ABORT);
    env->ReleaseIntArrayElements(jSrcIdx, si, JNI_ABORT);
    env->ReleaseFloatArrayElements(jRootMat, rm, JNI_ABORT);
    env->ReleaseFloatArrayElements(jOutVerts, ov, 0);
    env->ReleaseIntArrayElements(jOutIdx, oi, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_phnompenh_drive_engine_NativeEngine_computeVehicleDynamicsNative(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloat speed,
    jfloat steer,
    jfloat throttle,
    jfloat brake,
    jfloat timeSeconds,
    jboolean isMoto,
    jfloat slopePitch,
    jfloatArray jOutRollPitchBob
) {
    jfloat* out = env->GetFloatArrayElements(jOutRollPitchBob, nullptr);
    if (!out) return;

    const float spdRatio = std::min(1.0f, std::abs(speed) / 14.0f);
    const float roll = isMoto
        ? (-steer * 0.36f * spdRatio)
        : (steer * 0.055f * spdRatio);
    const float accelPitch = (brake - throttle * 0.72f) * 0.042f;
    const float idleBob = std::sin(timeSeconds * 19.0f) * 0.0045f +
                          std::sin(timeSeconds * 7.5f) * 0.004f * spdRatio;

    out[0] = roll;
    out[1] = accelPitch + slopePitch;
    out[2] = idleBob;

    env->ReleaseFloatArrayElements(jOutRollPitchBob, out, 0);
}

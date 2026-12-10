package com.phnompenh.drive.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.phnompenh.drive.engine.VehicleModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Real-time procedural vehicle & Phnom Penh city traffic audio synthesizer.
 * Replaces car radio music with realistic car/moto engine RPM, gear shifts,
 * road/wind noise, nearby passing cars/motos, and occasional distant city horns.
 */
object CityAudioEngine {
    private const val SAMPLE_RATE = 22050
    private const val TWO_PI = (2.0 * PI).toFloat()

    @Volatile private var running = false
    private var thread: Thread? = null

    // Lock-free telemetry updated from GL render thread
    @Volatile var onFoot: Boolean = true
    @Volatile var vehicleModel: Int = VehicleModel.SEDAN
    @Volatile var speedMps: Float = 0f
    @Volatile var throttle: Float = 0f
    @Volatile var brake: Float = 0f
    @Volatile var nearCarGain: Float = 0f
    @Volatile var nearMotoGain: Float = 0f

    fun updateState(
        onFoot: Boolean,
        model: Int,
        speed: Float,
        throttle: Float,
        brake: Float,
        nearCarGain: Float,
        nearMotoGain: Float
    ) {
        this.onFoot = onFoot
        this.vehicleModel = model
        this.speedMps = speed
        this.throttle = throttle
        this.brake = brake
        this.nearCarGain = nearCarGain
        this.nearMotoGain = nearMotoGain
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        thread = Thread({
            runAudioLoop()
        }, "PPDriveAudio").apply {
            priority = Thread.MAX_PRIORITY - 1
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.let {
            try {
                it.join(250)
            } catch (_: InterruptedException) {
            }
        }
        thread = null
    }

    private fun runAudioLoop() {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSamples = max(512, min(2048, if (minBuf > 0) minBuf / 2 else 1024))
        val pcm = ShortArray(bufSamples)

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSamples * 2 * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Throwable) {
            running = false
            return
        }

        try {
            track.play()
        } catch (_: Throwable) {
            try { track.release() } catch (_: Throwable) {}
            running = false
            return
        }

        val invSr = 1f / SAMPLE_RATE
        var engPhase = 0f
        var subPhase = 0f
        var carAmbPhase = 0f
        var motoAmbPhase = 0f
        var smoothRpm = 0f
        var smoothVol = 0f
        var smoothCarAmb = 0f
        var smoothMotoAmb = 0f
        var lpWind = 0f
        var lpEng = 0f
        var rng = 0x13579BDF

        // Distant city horn state
        var hornTimer = 4.5f
        var hornActive = 0f
        var hornGain = 0f
        var hornFreq1 = 392f
        var hornFreq2 = 494f
        var hornPhase1 = 0f
        var hornPhase2 = 0f

        while (running) {
            val isOnFoot = onFoot
            val model = vehicleModel
            val spd = abs(speedMps)
            val thr = throttle.coerceIn(0f, 1f)
            val brk = brake.coerceIn(0f, 1f)
            val targetCarAmb = nearCarGain.coerceIn(0f, 1f)
            val targetMotoAmb = nearMotoGain.coerceIn(0f, 1f)

            // Simulated 5-speed automatic transmission RPM curve
            val maxSpd = when (model) {
                VehicleModel.MOTO -> 34f
                VehicleModel.TUKTUK -> 20f
                VehicleModel.BUS, VehicleModel.TRUCK -> 24f
                else -> 36f
            }
            val spdNorm = (spd / maxSpd).coerceIn(0f, 1f)
            val gearPos = (spdNorm * 4.2f) % 1.0f
            val targetRpm = if (isOnFoot) {
                0f
            } else {
                (0.16f + gearPos * 0.54f + thr * 0.30f + spdNorm * 0.14f - brk * 0.08f).coerceIn(0.12f, 1.0f)
            }
            val targetEngVol = if (isOnFoot) 0f else (0.24f + thr * 0.24f + spdNorm * 0.26f)

            val blockDt = bufSamples * invSr
            if (hornActive <= 0f) {
                hornTimer -= blockDt
                if (hornTimer <= 0f) {
                    rng = rng xor (rng shl 13); rng = rng xor (rng ushr 17); rng = rng xor (rng shl 5)
                    val r0 = (rng and 0xFFFF) / 65535f
                    hornTimer = 6.0f + r0 * 9.0f
                    val trafficPres = max(targetCarAmb, targetMotoAmb)
                    if (trafficPres > 0.12f) {
                        val isMotoBeep = targetMotoAmb > targetCarAmb * 0.9f && (rng and 1) == 0
                        hornActive = if (isMotoBeep) 0.18f else 0.34f
                        hornGain = (0.04f + trafficPres * 0.09f).coerceAtMost(0.14f)
                        hornFreq1 = if (isMotoBeep) 620f else 392f
                        hornFreq2 = if (isMotoBeep) 624f else 494f
                    }
                }
            }

            for (i in 0 until bufSamples) {
                smoothRpm += (targetRpm - smoothRpm) * 0.0022f
                smoothVol += (targetEngVol - smoothVol) * 0.0020f
                smoothCarAmb += (targetCarAmb - smoothCarAmb) * 0.0012f
                smoothMotoAmb += (targetMotoAmb - smoothMotoAmb) * 0.0012f

                // White noise for road/tire/wind & city air
                rng = rng xor (rng shl 13)
                rng = rng xor (rng ushr 17)
                rng = rng xor (rng shl 5)
                val white = ((rng and 0xFFFF) / 32768f) - 1f
                lpWind += (white - lpWind) * (0.04f + spdNorm * 0.14f)

                var sample = lpWind * 0.018f // soft city air floor

                // 1. Player Vehicle Engine
                if (smoothVol > 0.005f) {
                    val fBase = when (model) {
                        VehicleModel.MOTO -> 42f + smoothRpm * 145f
                        VehicleModel.TUKTUK -> 32f + smoothRpm * 82f
                        VehicleModel.BUS, VehicleModel.TRUCK -> 23f + smoothRpm * 56f
                        VehicleModel.BOAT, VehicleModel.CANOE -> 30f + smoothRpm * 75f
                        else -> 28f + smoothRpm * 86f // SEDAN / SUV / PICKUP
                    }
                    engPhase += TWO_PI * fBase * invSr
                    if (engPhase >= TWO_PI) engPhase -= TWO_PI
                    subPhase += TWO_PI * (fBase * 0.5f) * invSr
                    if (subPhase >= TWO_PI) subPhase -= TWO_PI

                    val rawEng = when (model) {
                        VehicleModel.MOTO -> {
                            // Crisp high-revving motorcycle exhaust
                            val s1 = sin(engPhase)
                            val s2 = sin(engPhase * 2f) * 0.72f
                            val s3 = sin(engPhase * 3f) * 0.44f
                            val s4 = sin(engPhase * 4f) * 0.22f
                            tanh((s1 + s2 + s3 + s4) * 0.95f)
                        }
                        VehicleModel.TUKTUK -> {
                            // Classic Phnom Penh tuk-tuk putt-putt thump
                            val pulse = 0.65f + 0.35f * sin(subPhase)
                            val s1 = sin(engPhase) + sin(engPhase * 2f) * 0.58f + sin(engPhase * 3f) * 0.28f
                            tanh(s1 * pulse)
                        }
                        VehicleModel.BUS, VehicleModel.TRUCK -> {
                            // Deep diesel rumble
                            val s1 = sin(subPhase) * 0.6f + sin(engPhase) + sin(engPhase * 2f) * 0.42f
                            tanh(s1 * 0.85f)
                        }
                        VehicleModel.BOAT, VehicleModel.CANOE -> {
                            sin(engPhase) * 0.65f + sin(engPhase * 2f) * 0.28f + lpWind * 0.35f
                        }
                        else -> {
                            // Smooth 4-cylinder / V6 car engine
                            val s1 = sin(engPhase)
                            val s2 = sin(engPhase * 2f) * 0.62f
                            val s3 = sin(engPhase * 3f) * 0.32f
                            val s4 = sin(engPhase * 4f) * 0.14f
                            tanh((s1 + s2 + s3 + s4) * 0.78f)
                        }
                    }

                    // Warm low-pass filter on engine so it never sounds buzzy
                    val lpCut = if (model == VehicleModel.MOTO) 0.28f else 0.16f + thr * 0.08f
                    lpEng += (rawEng - lpEng) * lpCut
                    val tireNoise = lpWind * (0.04f + spdNorm * 0.22f)
                    sample += lpEng * smoothVol * 0.62f + tireNoise * (if (isOnFoot) 0f else 1f)
                }

                // 2. Nearby City Traffic Cars & Motos
                if (smoothCarAmb > 0.01f) {
                    val carAmbF = 44f + 8f * sin(subPhase * 0.07f + 0.5f)
                    carAmbPhase += TWO_PI * carAmbF * invSr
                    if (carAmbPhase >= TWO_PI) carAmbPhase -= TWO_PI
                    val cHum = sin(carAmbPhase) * 0.6f + sin(carAmbPhase * 2f) * 0.35f + lpWind * 0.25f
                    sample += cHum * smoothCarAmb * 0.16f
                }
                if (smoothMotoAmb > 0.01f) {
                    val motoAmbF = 92f + 18f * sin(subPhase * 0.11f)
                    motoAmbPhase += TWO_PI * motoAmbF * invSr
                    if (motoAmbPhase >= TWO_PI) motoAmbPhase -= TWO_PI
                    val mHum = sin(motoAmbPhase) * 0.55f + sin(motoAmbPhase * 2f) * 0.42f + sin(motoAmbPhase * 3f) * 0.22f
                    sample += mHum * smoothMotoAmb * 0.13f
                }

                // 3. Occasional distant city horn
                if (hornActive > 0f) {
                    hornActive -= invSr
                    hornPhase1 += TWO_PI * hornFreq1 * invSr
                    if (hornPhase1 >= TWO_PI) hornPhase1 -= TWO_PI
                    hornPhase2 += TWO_PI * hornFreq2 * invSr
                    if (hornPhase2 >= TWO_PI) hornPhase2 -= TWO_PI
                    val env = min(1f, hornActive * 18f)
                    val hSig = (sin(hornPhase1) + sin(hornPhase2) * 0.85f) * 0.5f
                    sample += hSig * hornGain * env
                }

                val clamped = tanh(sample * 1.15f).coerceIn(-0.98f, 0.98f)
                pcm[i] = (clamped * 32767f).toInt().toShort()
            }

            val written = try {
                track.write(pcm, 0, bufSamples)
            } catch (_: Throwable) {
                break
            }
            if (written < 0) break
        }

        try { track.stop() } catch (_: Throwable) {}
        try { track.release() } catch (_: Throwable) {}
    }
}

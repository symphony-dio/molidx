package com.molidx.overlay

import kotlin.math.sin

/** Shared standard Cubism controls. Screen-space left/right match the source artwork. */
internal enum class Control {
    ParamAngleX,
    ParamAngleY,
    ParamBreath,
    ParamEyeLOpen,
    ParamEyeROpen,
    ParamEyeBallX,
    ParamEyeBallY,
    ParamMouthOpenY,
    ParamMouthForm,
    ParamRub,
    ParamCheek,
    ParamHairSide,
    ParamHairBack,
    ParamHairFront,
    ParamSprout,
    ParamBell,
    ParamAngleZ,
    ParamBodyAngleZ,
    ParamLift,
    ParamJump,
    ParamReach,
    ParamWave,
    ParamAdjust,
}

internal class PetParameters {
    val values = FloatArray(Control.entries.size)
    operator fun get(key: Control) = values[key.ordinal]
    private operator fun set(key: Control, value: Float) { values[key.ordinal] = value }
    private var focusTime = -5000L
    var idleWeight = 1f
        private set
    private var focusX = 0f
    private var focusY = 0f
    private var gazeX = 0f
    private var gazeY = 0f
    private var lastUpdate = -1L
    private var sway = 0f
    private var bounce = 0f
    private var flower = 0f
    private var hair = 0f

    fun look(x: Float, y: Float, now: Long) {
        focusX = x.coerceIn(-1f, 1f)
        focusY = y.coerceIn(-1f, 1f)
        focusTime = now
    }

    fun update(rig: PetRig, motion: PetMotion, now: Long) {
        val focus = (1f - (now - focusTime - 420) / 650f).coerceIn(0f, 1f)
        val elapsed = (now - lastUpdate).coerceIn(0L, 48L)
        lastUpdate = now
        val follow = 1f - kotlin.math.exp(-elapsed / 100f)
        gazeX += (focusX * focus - gazeX) * follow
        gazeY += (focusY * focus - gazeY) * follow
        sway = rig.sway
        bounce = rig.bounce
        flower = rig.flower
        hair = rig.hair
        idleWeight = if (rig.speaking || motion != PetMotion.IDLE) 0f else
            (1f - maxOf(focus, kotlin.math.abs(rig.sway) * 3f, kotlin.math.abs(rig.bounce) * 3f)).coerceIn(0f, 1f)
        val drift = sin((now % 6000) * (2 * Math.PI / 6000)).toFloat()
        val x = (focusX * focus + rig.sway * 0.65f + drift * 0.36f * (1f - focus)).coerceIn(-1f, 1f)
        val y = (focusY * focus + rig.bounce + 0.18f * rig.breath).coerceIn(-1f, 1f)
        this[Control.ParamAngleX] = 23f * x
        this[Control.ParamAngleY] = 17f * y
        this[Control.ParamAngleZ] = rig.tilt / 0.7f
        this[Control.ParamBodyAngleZ] = rig.sway * 4f + drift * 1.6f
        this[Control.ParamEyeBallX] = x
        this[Control.ParamEyeBallY] = y
        this[Control.ParamEyeLOpen] = rig.eyes
        this[Control.ParamEyeROpen] = rig.eyes
        this[Control.ParamMouthOpenY] = rig.mouth
        this[Control.ParamMouthForm] = if (rig.speaking) 0.4f else if (motion.sleepy) -0.55f else 0.15f
        this[Control.ParamRub] = rig.rubbing
        this[Control.ParamLift] = 0f // Releasing the idle track must also release the bouquet.
        this[Control.ParamJump] = 0f
        this[Control.ParamReach] = 0f
        this[Control.ParamWave] = 0f
        this[Control.ParamAdjust] = 0f
        this[Control.ParamCheek] = if (motion.blush && !rig.speaking) 1f else 0f
        this[Control.ParamBreath] = 0.5f + 0.5f * rig.breath
        val swing = (rig.sway * 0.84f + rig.tilt * 0.04f).coerceIn(-1f, 1f)
        this[Control.ParamHairSide] = swing
        this[Control.ParamHairBack] = swing * 0.92f - 0.06f * rig.breath
        this[Control.ParamHairFront] = swing * 0.7f
        this[Control.ParamSprout] = -swing * 0.85f
        this[Control.ParamBell] = swing
    }

    /** Add touch to the sampled pose. Do not swap the entire face/body at a spring zero crossing. */
    fun addJasmineMotion() {
        this[Control.ParamEyeBallX] = (this[Control.ParamEyeBallX] + gazeX + sway * 0.44f).coerceIn(-1f, 1f)
        this[Control.ParamEyeBallY] = (this[Control.ParamEyeBallY] + gazeY + bounce * 0.62f).coerceIn(-1f, 1f)
        this[Control.ParamAngleX] = (this[Control.ParamAngleX] + gazeX * 13f + sway * 11f).coerceIn(-30f, 30f)
        this[Control.ParamAngleY] = (this[Control.ParamAngleY] + gazeY * 10f + bounce * 12f).coerceIn(-30f, 30f)
        this[Control.ParamAngleZ] += sway * 5f
        this[Control.ParamBodyAngleZ] += sway * 3f
        this[Control.ParamHairSide] = softLimit(this[Control.ParamHairSide] * 1.14f + sway * 1.24f + hair * 0.52f + bounce * 0.22f)
        this[Control.ParamHairBack] = softLimit(this[Control.ParamHairBack] * 1.16f + sway * 1.16f + hair * 0.78f + bounce * 0.28f)
        this[Control.ParamHairFront] = softLimit(this[Control.ParamHairFront] * 1.10f + sway * 0.84f + bounce * 0.32f)
        this[Control.ParamSprout] = softLimit(this[Control.ParamSprout] + flower)
        this[Control.ParamBell] = softLimit(this[Control.ParamBell] + sway * 0.82f)
    }

    private fun softLimit(value: Float): Float {
        val excess = kotlin.math.abs(value) - 0.8f
        if (excess <= 0f) return value
        return kotlin.math.sign(value) * (0.8f + excess / (1f + 5f * excess))
    }
}

/** Weight of a non-neutral sample. Endpoints are measured from the editor, not a MOC parser. */
internal fun sampleWeight(key: Control, at: Float, v: Float): Float {
    val w = when (key) {
        Control.ParamEyeLOpen, Control.ParamEyeROpen -> when {
            at == 0f -> 1f - v / 0.18f
            v <= 0.18f -> v / 0.18f
            else -> (1f - v) / 0.82f
        }
        Control.ParamMouthOpenY, Control.ParamRub -> {
            val mid = if (key == Control.ParamRub) 0.5f else 0.15f
            when {
                at == 1f -> (v - mid) / (1f - mid)
                v <= mid -> v / mid
                else -> (1f - v) / (1f - mid)
            }
        }
        Control.ParamWave, Control.ParamAdjust -> 1f - 4f * kotlin.math.abs(v - at)
        else -> v / at // Includes Jump at ±1 and Reach at +1.
    }
    return w.coerceIn(0f, 1f)
}

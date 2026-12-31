package com.molidx.overlay

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

/** One reusable pose per view. All animation times are monotonic milliseconds. */
internal class PetRig {
    var breath = 0f; private set
    var eyes = 1f; private set
    var mouth = 0f; private set
    var sway = 0f; private set
    var bounce = 0f; private set
    var flower = 0f; private set
    var hair = 0f; private set
    var tilt = 0f; private set
    var rubbing = 0f; private set
    var speaking = false; private set

    private var lastTime = -1L
    private var velocity = 0f
    private var liftVelocity = 0f
    private var flowerVelocity = 0f
    private var hairVelocity = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var replyLength = 0
    private var speechStart = 0L
    private var speech = ""
    private var voiced = false
    private var motionStart = 0L
    private var previous = PetMotion.IDLE

    fun drag(dxDp: Float, dyDp: Float) {
        dragX += dxDp
        dragY -= dyDp
    }

    // PetDelta and the final PetReply both contain the whole answer. Only enqueue new
    // characters, never reset the current syllable for each arriving network chunk.
    fun reply(snapshot: String, now: Long) {
        val text = snapshot.trim()
        if (text.length <= replyLength) return
        val first = replyLength
        replyLength = text.length
        val elapsed = if (speechStart < 0) 0L else (now - speechStart).coerceAtLeast(0)
        val played = (elapsed / REPLY_MS).coerceAtMost(speech.length.toLong()).toInt()
        val pending = if (first == 0) "" else speech.drop(played)
        // Start on the first rendered frame, even if model loading is still in progress.
        speechStart = if (pending.isEmpty() || speechStart < 0) -1L else now - elapsed % REPLY_MS
        voiced = false
        // Keep at most 3.6 seconds of lip movement queued, even for a long answer.
        val count = minOf(text.length - first, 20 - pending.length)
        speech = pending + text.substring(first, first + count)
    }

    fun say(text: String, now: Long, withVoice: Boolean = false) {
        replyLength = 0
        voiced = withVoice && text.isNotEmpty()
        speech = text.take(if (voiced) 240 else 120)
        speechStart = now
    }

    private fun lips(now: Long): Float {
        if (speechStart < 0) speechStart = now
        val elapsed = (now - speechStart).coerceAtLeast(0)
        val period = if (replyLength > 0) REPLY_MS else 150L
        val index = elapsed / period
        // Engines without word markers still provide start/done. Bound stale callbacks.
        speaking = index < speech.length || (voiced && elapsed < 120_000)
        if (!speaking) {
            voiced = false
            speech = ""
            return 0f
        }
        val c = speech.getOrNull(index.toInt()) ?: '啊'
        if (c.isWhitespace() || c in "，。！？；：、,.!?;:…*#`") return 0f
        val opening = sin(PI * (elapsed % period) / period).toFloat()
        if (replyLength > 0) return (0.82f + (c.code % 5) * 0.045f) * opening * (2f - opening)
        val amplitude = 0.64f + (c.code % 5) * 0.09f
        return amplitude * opening
    }

    fun update(now: Long, motion: PetMotion) {
        if (motion != previous) {
            previous = motion
            motionStart = now
        }
        // Integrate distance once per rendered frame, not once per touch event.
        val gap = if (lastTime < 0) 0L else now - lastTime
        lastTime = now
        if (gap > 0) stepDrag(gap)
        breath = sin(2 * PI * (now % 3400) / 3400).toFloat()
        val blinkTime = now % 10200
        val distance = minOf(abs(blinkTime - 2150), abs(blinkTime - 6060), abs(blinkTime - 6420))
        eyes = ((distance - 20) / 94f).coerceIn(0f, 1f)
        mouth = lips(now)
        val age = (now - motionStart).coerceAtLeast(0)
        val blend = (min(age, motion.holdMs - age) / 260f).coerceIn(0f, 1f)
        val wave = sin(2 * PI * (age % 1650) / 1650).toFloat()
        tilt = 2.2f * sin(2 * PI * (now % 5300) / 5300).toFloat() + sway * 5f
        rubbing = 0f
        if (speaking) return
        when (motion) {
            PetMotion.YAWN -> {
                val strength = sin(PI * (age.toDouble() / motion.holdMs).coerceIn(0.0, 1.0)).toFloat()
                eyes *= (1f - 1.5f * strength).coerceAtLeast(0f)
                mouth = strength
                tilt -= 6f * strength
            }
            PetMotion.RUB_EYES -> {
                rubbing = blend * (0.95f + 0.05f * sin(age * 0.024f))
                eyes *= 1f - blend
                tilt += 6f * blend
            }
            PetMotion.HUMMING -> {
                mouth = (0.45f + 0.35f * wave) * blend
                tilt += motion.sway * wave * blend
            }
            PetMotion.SHY -> {
                tilt -= 7f * blend
                eyes *= 1f - blend
            }
            else -> Unit // Idle and the additional Jasmine clips are driven by their tracks.
        }
        tilt = tilt.coerceIn(-9f, 9f)
    }

    private fun stepDrag(gap: Long) {
        if (gap > 500L) {
            sway = 0f; bounce = 0f; flower = 0f
            velocity = 0f; liftVelocity = 0f; flowerVelocity = 0f
            hair = 0f; hairVelocity = 0f
        }
        var remaining = gap.coerceAtMost(80L) / 1000f
        val targetX = 0.84f * tanh(dragX / (240f * remaining))
        val targetY = 0.78f * tanh(dragY / (280f * remaining))
        dragX = 0f; dragY = 0f
        while (remaining > 0f) {
            val dt = min(remaining, 0.004f)
            velocity += (196f * (targetX - sway) - 17f * velocity) * dt
            liftVelocity += (225f * (targetY - bounce) - 20f * liftVelocity) * dt
            sway = (sway + velocity * dt).coerceIn(-1f, 1f)
            bounce = (bounce + liftVelocity * dt).coerceIn(-1f, 1f)
            // The head flower trails the turn, including a small vertical response.
            flowerVelocity += (256f * (-0.88f * sway + 0.28f * bounce - flower) - 21f * flowerVelocity) * dt
            flower = (flower + flowerVelocity * dt).coerceIn(-1f, 1f)
            // Longer, less damped tails keep trailing after the head changes direction.
            hairVelocity += (169f * (0.85f * sway + 0.72f * bounce - hair) - 13f * hairVelocity) * dt
            hair = (hair + hairVelocity * dt).coerceIn(-1f, 1f)
            remaining -= dt
        }
    }

    private companion object { const val REPLY_MS = 180L }
}

/** Raw screen coordinates in dp: local touch coordinates move with the overlay. */
internal class DragRelease {
    private var lastTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var dx = 0f
    private var dy = 0f

    fun start(x: Float, y: Float, time: Long) {
        lastX = x; lastY = y; lastTime = time
        dx = 0f; dy = 0f
    }

    fun move(x: Float, y: Float, time: Long): Boolean {
        // Integrate velocity over a 60 ms exponential window. A pause before release
        // decays even a fast drag; an isolated touch-slop crossing is too short.
        val dt = (time - lastTime).coerceAtLeast(0) / 60f
        val decay = kotlin.math.exp(-dt)
        val scale = if (dt == 0f) 1f else (1f - decay) / dt
        dx = dx * decay + (x - lastX) * scale
        dy = dy * decay + (y - lastY) * scale
        lastX = x; lastY = y; lastTime = time
        return dx * dx + dy * dy >= 28f * 28f
    }
}

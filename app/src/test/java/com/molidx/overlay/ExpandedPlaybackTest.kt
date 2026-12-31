package com.molidx.overlay

import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExpandedPlaybackTest {
    @Test fun shuffleCoversEachIdleOnceAndNeverRepeatsAtTheSeam() {
        val deck = JasmineRotation(Random(21))
        val expected = PetMotion.entries.toSet() - setOf(PetMotion.IDLE, PetMotion.SHY, PetMotion.STUMBLE)
        var last = PetMotion.IDLE
        repeat(100) {
            val round = List(expected.size) { deck.next() }
            assertNotEquals(last, round.first())
            assertEquals(expected, round.toSet())
            last = round.last()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun onlyJasmineReactsToDragAndNoticingStillInterruptsHumming() = runTest {
        val idle = PetIdleController()
        idle.start(this, jasmine = true)
        // At most 14 gestures including a 6.4s wait and up to 6.3s playback.
        var ticks = 1800
        while (idle.motion.value != PetMotion.HUMMING && ticks-- > 0) advanceTimeBy(100L)
        assertEquals(PetMotion.HUMMING, idle.motion.value)
        idle.notice()
        assertEquals(PetMotion.SHY, idle.motion.value)
        advanceTimeBy(PetMotion.SHY.holdMs - 80L)
        idle.stumble()
        advanceTimeBy(PetMotion.STUMBLE.holdMs - 1L)
        assertEquals(PetMotion.STUMBLE, idle.motion.value)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(PetMotion.IDLE, idle.motion.value)
        idle.stumble()
        idle.start(this, jasmine = false)
        idle.stumble()
        assertEquals(PetMotion.IDLE, idle.motion.value)
        val classic = setOf(PetMotion.IDLE, PetMotion.YAWN, PetMotion.RUB_EYES, PetMotion.HUMMING)
        repeat(100) {
            advanceTimeBy(1000L)
            assertTrue(idle.motion.value in classic)
        }
        idle.stop()
    }

    @Test fun releaseDependsOnRecentRawSpeedNotTotalDistanceOrMoveBatching() {
        fun release(step: Int, speed: Float, wait: Long = 0L): Boolean {
            val drag = DragRelease()
            drag.start(100f, 500f, 0L)
            for (t in step..240 step step) drag.move(100f, 500f - t * speed, t.toLong())
            return drag.move(100f, 500f - 240f * speed, 240L + wait)
        }
        for (step in listOf(8, 16, 40)) {
            assertTrue(release(step, 0.75f))
            assertFalse(release(step, 0.75f, 180L))
            assertFalse(release(step, 0.3f))
        }
    }

    @Test fun verticalDragMovesTheTailsInBothDirectionsThenSettles() {
        for (dir in listOf(-1f, 1f)) {
            val rig = PetRig()
            val p = PetParameters()
            for (t in 0L..2000L step 16L) {
                if (t in 16L..320L) rig.drag(0f, -dir * 8f)
                rig.update(t, PetMotion.IDLE)
                p.update(rig, PetMotion.IDLE, t)
                p.values.fill(0f) // isolate the touch layer from recorded hair motion
                p.addJasmineMotion()
                for (key in listOf(Control.ParamHairSide, Control.ParamHairBack, Control.ParamHairFront)) {
                    assertTrue(p[key] in -1f..1f)
                    if (t == 320L) assertTrue(dir * p[key] > 0.15f)
                    if (t == 2000L) assertEquals(0f, p[key], 0.001f)
                }
            }
        }
    }

    @Test fun meshWeightsInterpolateAdjacentQuarterKeysAndSignedJump() {
        assertEquals(0.6f, sampleWeight(Control.ParamJump, -1f, -0.6f), 0f)
        assertEquals(0f, sampleWeight(Control.ParamJump, 1f, -0.6f), 0f)
        assertEquals(0.7f, sampleWeight(Control.ParamReach, 1f, 0.7f), 0f)
        for (key in listOf(Control.ParamWave, Control.ParamAdjust)) {
            for (i in 0..100) {
                val v = i / 100f
                var weight = 0f
                var sum = 0f
                for (j in 0..4) {
                    val at = j / 4f
                    val w = sampleWeight(key, at, v)
                    weight += w
                    sum += w * at
                    if (abs(v - at) >= 0.25f) assertEquals(0f, w, 0.00001f)
                }
                assertEquals(1f, weight, 0.00001f)
                assertEquals(v, sum, 0.00001f)
            }
        }
    }

    @Test fun speechBlendsOutOfAnOpenYawnBeforeItsFirstSyllablePeaks() {
        val tracks = DewTracks("""{"ids":["ParamMouthOpenY"],"intro":0,"loop":1,"frames":[[0]],"actions":{"YAWN":[[0.85]]}}""")
        val p = PetParameters()
        val rig = PetRig()
        fun frame(t: Long): Float {
            rig.update(t, PetMotion.YAWN)
            p.update(rig, PetMotion.YAWN, t)
            tracks.apply(t, p, 1f, PetMotion.YAWN, rig.speaking)
            return p[Control.ParamMouthOpenY]
        }
        frame(0)
        val before = frame(1600)
        assertEquals(0.85f, before, 0.001f)
        rig.reply("你，好", 1616)
        assertEquals(before, frame(1616), 0.001f)
        assertEquals(frame(1706), rig.mouth, 0.001f)
        assertEquals(0f, frame(1886), 0.001f)
    }

    private fun load() = File("../art/Jasmine/Runtime/jasmine-tracks.json").readText()

    @Test fun everyNewClipUsesTheNativeClockAndFullParameterList() {
        val json = JSONObject(load())
        val ids = json.getJSONArray("ids")
        assertEquals(Control.entries.map { it.name }, List(ids.length()) { ids.getString(it) })
        val actions = json.getJSONObject("actions")
        val motions = PetMotion.entries.drop(5)
        assertEquals(12, motions.size)
        for (motion in motions) {
            val clip = actions.getJSONArray(motion.name)
            assertEquals(motion.name, motion.holdMs, clip.length() * 1000L / 30)
            for (i in 0 until clip.length()) assertEquals(ids.length(), clip.getJSONArray(i).length())
        }
    }

    @Test fun previewsCanInterruptOrRestartWithoutCombiningIncompatibleArms() {
        val tracks = DewTracks(load())
        val p = PetParameters()
        val rig = PetRig()
        var t = 0L
        fun play(motion: PetMotion, duration: Long, restart: Boolean = false) {
            for (age in 0L until duration step 16L) {
                val before = p.values.copyOf()
                rig.update(t, motion)
                p.update(rig, motion, t)
                tracks.apply(t, p, p.idleWeight, motion, rig.speaking, restart && age == 0L)
                val wave = p[Control.ParamWave]
                val adjust = p[Control.ParamAdjust]
                if (wave > 0.0001f || adjust > 0.0001f) {
                    assertEquals(0f, wave * adjust, 0.0001f)
                    for (key in listOf(Control.ParamLift, Control.ParamRub, Control.ParamReach)) {
                        assertEquals("$motion $t $key", 0f, p[key], 0.0001f)
                    }
                }
                if (t > 0L) for (key in listOf(Control.ParamWave, Control.ParamAdjust)) {
                    assertTrue("$motion $t $key", abs(before[key.ordinal] - p[key]) < 0.16f)
                }
                t += 16L
            }
        }
        play(PetMotion.IDLE, 900L)
        play(PetMotion.WAVE, 900L)
        assertTrue(p[Control.ParamWave] > 0.7f)
        play(PetMotion.WAVE, 600L, restart = true)
        assertTrue(p[Control.ParamWave] < 0.8f)
        play(PetMotion.OFFER, 1800L)
        assertTrue(p[Control.ParamReach] > 0.6f)
        play(PetMotion.WAVE, 1000L)
        play(PetMotion.FIX_FLOWER, 64L)
        play(PetMotion.RUB_EYES, 64L)
        play(PetMotion.FIX_FLOWER, 1400L)
        assertTrue(p[Control.ParamAdjust] > 0.8f)
        rig.reply("你好", t)
        play(PetMotion.FIX_FLOWER, 96L)
        assertTrue(p[Control.ParamMouthOpenY] > 0.7f && p[Control.ParamAdjust] > 0.8f)
        rig.say("", t)
        val mouth = p[Control.ParamMouthOpenY]
        play(PetMotion.STUMBLE, 16L)
        assertEquals(mouth, p[Control.ParamMouthOpenY], 0.05f)
        play(PetMotion.STUMBLE, 800L)
        assertTrue(p[Control.ParamJump] < -0.2f)
        assertEquals(0f, p[Control.ParamAdjust], 0.0001f)
    }
}

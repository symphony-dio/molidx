package com.molidx.overlay

import com.molidx.data.SkinEntry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

class SkinProbeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun ignoresTransparentRgbAndStrayPixelsButAcceptsSmallTranslucentModels() {
        val pixels = IntArray(PROBE_SIZE * PROBE_SIZE) { 0x00ffffff }
        assertThrows(IllegalArgumentException::class.java) { verifyVisibleFrame(pixels) }
        pixels[300] = -1
        assertThrows(IllegalArgumentException::class.java) { verifyVisibleFrame(pixels) }
        for (y in 20..37) pixels.fill(0x40000000, y * PROBE_SIZE + 10, y * PROBE_SIZE + 18)
        verifyVisibleFrame(pixels)
    }

    @Test fun absentControlsAreAdvisoryAndNeverInventedFromTheManifest() {
        assertEquals("", optionalControlHint(Control.entries.toSet()))
        val hint = optionalControlHint(setOf(Control.ParamEyeLOpen, Control.ParamEyeROpen))
        assertTrue(hint.contains("可选"))
        assertTrue(hint.contains("ParamMouthOpenY"))
        assertFalse(hint.contains("ParamEyeLOpen"))
        assertTrue(optionalControlHint(emptySet()).contains("不影响显示"))
    }

    @Test fun externalChecksCannotResolveToBuiltinKeysOrOtherFiles() {
        val name = "pet-test.zip"
        val skin = SkinEntry("skin:test", "测试", SkinEntry.TYPE_LIVE2D, name, name)
        assertEquals(name, externalProbeName(skin))
        assertThrows(IllegalArgumentException::class.java) { externalProbeName(skin.copy(renderModel = "dew")) }
        for (bad in listOf("", "dew", "jasmine", "pet-a/../x.zip", "pet-a\\x.zip", "pet-x.zip.png")) {
            assertThrows(IllegalArgumentException::class.java) {
                externalProbeName(skin.copy(fileName = bad, renderModel = bad))
            }
        }
    }

    @Test fun stagePassesTheClosedCopyToTheProbeAndRollsBackBothFilesOnFailure() {
        val dir = temp.root
        val original = temp.newFile("pet-existing.zip").apply { writeText("original") }
        val bytes = byteArrayOf(1, 2, 3)
        assertThrows(IllegalArgumentException::class.java) {
            stageAndProbe(dir, { bytes.inputStream() }) { name ->
                assertArrayEquals(bytes, File(dir, name).readBytes())
                File(dir, "$name.png").writeText("partial")
                verifyVisibleFrame(IntArray(PROBE_SIZE * PROBE_SIZE))
            }
        }
        assertEquals(listOf(original.name), dir.list()!!.toList())
        assertEquals("original", original.readText())
        assertThrows(IOException::class.java) {
            stageAndProbe(dir, { throw IOException() }) { fail("must not probe a failed copy") }
        }
        assertEquals(listOf(original.name), dir.list()!!.toList())
    }

    @Test fun successfulStageKeepsItsPreviewAndFailedRefreshCannotReplaceIt() {
        val dir = temp.root
        val name = stageAndProbe(dir, { byteArrayOf(1).inputStream() }) { zip ->
            writeSkinPreview(File(dir, "$zip.png")) { it.write(9); true }
        }
        assertTrue(File(dir, name).isFile)
        val target = File(dir, "$name.png")
        assertArrayEquals(byteArrayOf(9), target.readBytes())
        assertThrows(IllegalArgumentException::class.java) {
            writeSkinPreview(target) { it.write(42); false }
        }
        assertThrows(IllegalArgumentException::class.java) { writeSkinPreview(target) { true } }
        assertArrayEquals(byteArrayOf(9), target.readBytes())
        assertEquals(setOf(name, "$name.png"), dir.list()!!.toSet())
    }

    @Test fun diagnosticsHidePrivatePathsPreserveKnownHintsAndRespectCancellation() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            skinStep("请检查模型包") { throw IllegalArgumentException("/private/secret.zip") }
        }
        assertEquals("请检查模型包", failure.message)
        val known = ModelArchiveException("请检查清单")
        assertSame(known, assertThrows(IllegalArgumentException::class.java) {
            skinStep("复制失败") { throw known }
        })
        assertThrows(CancellationException::class.java) {
            skinStep("复制失败") { throw CancellationException() }
        }
    }
}

package com.molidx.overlay

import com.molidx.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkinSwitchTest {
    @get:Rule val temp = TemporaryFolder()

    private fun library(n: Int): SkinLibrary {
        val original = migrateSkinLibrary(null, Settings(), temp.root)
        return original.copy(skins = original.skins + List(n) { i ->
            val name = "pet-$i.zip"
            SkinEntry("skin:$i", "示例 $i", SkinEntry.TYPE_LIVE2D, name, name, "$name.png",
                sizeBytes = 4096L - i, importedAt = i.toLong(), favorite = i == 3)
        })
    }

    @Test fun twentyQueuedSelectionsSurviveRestartAndOutOfOrderResults() = runBlocking {
        val queue = SkinCommands()
        val index = temp.newFile("skin-library.json")
        var data = library(30)
        val preview = SkinLoad()
        val overlay = SkinLoad()
        val results = mutableListOf<Triple<Long, Long, String>>()
        val order = mutableListOf<Int>()
        val jobs = List(20) { i ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                // Alternate between repeated keys so equality of the filename alone is not enough.
                val id = "skin:${i % 3}"
                val model = queue.run {
                    val next = data.copy(currentSkinId = id)
                    assertTrue(writeSkinIndex(index, next))
                    data = SkinLibraryCodec.decode(index.readText())
                    order += i
                    data.applyTo(Settings(), true).petModel
                }
                overlay.invalidate()
                preview.invalidate()
                results += Triple(overlay.ticket(), preview.ticket(), model)
            }
        }
        jobs.joinAll()
        assertEquals((0..19).toList(), order)
        val saved = SkinLibraryCodec.decode(index.readText())
        assertEquals("skin:1", saved.currentSkinId)
        val expected = saved.entry(saved.currentSkinId)!!.fileName
        assertEquals(listOf(expected), results.reversed().filter { overlay.accepts(it.first) }.map { it.third })
        assertEquals(listOf(expected), results.filter { preview.accepts(it.second) }.map { it.third })
        preview.invalidate()
        assertFalse(preview.accepts(results.last().second))
        assertTrue(overlay.accepts(results.last().first))
        val portable = saved.applyTo(Settings(), false)
        assertEquals("", portable.petModel)
        assertEquals(expected, portable.importedPet)
        assertEquals(expected, saved.applyTo(portable, true).petModel)
    }

    @Test fun oneAndThirtySkinInventoriesKeepOnlyOnePageOfStaticImages() {
        for (n in listOf(1, 30)) {
            val data = library(n)
            val before = SkinLibraryCodec.encode(data)
            val decoded = SkinLibraryCodec.decode(before)
            for (sort in SkinOrder.entries) {
                val list = decoded.catalog(false, sort)
                assertEquals(n, list.size)
                assertEquals(n, list.map { it.id }.distinct().size)
                assertEquals(minOf(8, n), list.take(SKINS_PER_PAGE).size)
                assertEquals(4, decoded.catalog(true, sort).size)
            }
            if (n == 30) {
                assertEquals("skin:3", decoded.catalog(false, SkinOrder.FAVORITES).first().id)
                assertEquals("skin:29", decoded.catalog(false, SkinOrder.RECENT).first().id)
                assertEquals("skin:0", decoded.catalog(false, SkinOrder.SIZE).first().id)
            }
            assertEquals(before, SkinLibraryCodec.encode(decoded))
            assertTrue(temp.root.listFiles()!!.isEmpty()) // catalog never opens archives
        }
    }
}

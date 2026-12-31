package com.molidx.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkinOperationsTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = temp.root
    private val index get() = File(dir, "skin-library.json")
    private val library get() = loadSkinLibrary(index, Settings(), coreAvailable = true).library
    private val operations get() = SkinOperations(dir) { writeSkinIndex(index, it) }
    private val stage = "pet-staging-test.zip"

    // Structurally valid deterministic archive. The native trial render is upstream of this boundary.
    private fun prepare(version: String = "1", pkg: String = "fox"): String {
        ZipOutputStream(File(dir, stage).outputStream()).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name).apply { time = 1_600_000_000_000L })
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            add("fox.model3.json", """{
                "Version":3,"FileReferences":{"Moc":"a.moc3","Textures":["a.png"]},
                "Molidx":{"Name":"小狐","Author":"作者","Description":"简介","Version":"$version","PackageId":"$pkg"}
            }""")
            add("a.moc3", "MOC3")
            add("a.png", "texture")
        }
        File(dir, "$stage.png").writeText("preview-$version")
        return stage
    }

    private fun added(result: SkinInstallResult) = (result as SkinInstallResult.Added).entry
    private fun assertGone(name: String) {
        assertFalse(File(dir, name).exists())
        assertFalse(File(dir, "$name.png").exists())
    }

    @Test fun metadataPreviewAndDigestSurviveRestartAndDuplicatesDoNotSwitch() {
        val fox = added(operations.install(library, prepare()))
        assertEquals("小狐", fox.name)
        assertEquals("作者", fox.author)
        assertEquals("简介", fox.description)
        assertEquals("1", fox.version)
        assertEquals("fox", fox.packageId)
        assertEquals("${fox.fileName}.png", fox.thumbnailPath)
        assertEquals("preview-1", File(dir, fox.thumbnailPath).readText())
        assertEquals(fox, library.entry(fox.id))
        assertEquals(File(dir, fox.fileName).length() + File(dir, fox.thumbnailPath).length(), library.usedBytes)
        val second = added(operations.install(library, prepare(pkg = "other")))
        assertEquals(SkinInstallResult.Duplicate(fox), operations.install(library, prepare(), saveAsNew = true))
        assertEquals(second.id, library.currentSkinId)
        assertGone(stage)
    }

    @Test fun conflictWaitsForDecisionAndReplacementRetainsIdFavoriteAndCustomName() {
        val old = added(operations.install(library, prepare(), displayName = "昵称"))
        val favorite = library.editEntry(old.id) { it.copy(favorite = true) }!!
        assertTrue(writeSkinIndex(index, favorite))
        val conflict = operations.install(library, prepare("2")) as SkinInstallResult.Conflict
        assertEquals(old.id, conflict.entry.id)
        assertEquals(favorite, library)
        assertTrue(File(dir, stage).exists())
        assertTrue(File(dir, "$stage.png").exists())
        val updated = added(operations.install(library, stage, replaceId = old.id))
        assertEquals(old.id, updated.id)
        assertEquals("昵称", updated.name)
        assertEquals("2", updated.version)
        assertTrue(updated.favorite)
        assertGone(old.fileName)
        assertGone(stage)
        assertEquals(updated, library.entry(old.id))
        // Reinstalling the first digest must not reuse the stable ID that now belongs to v2.
        val copy = added(operations.install(library, prepare(), saveAsNew = true))
        assertNotEquals(updated.id, copy.id)
        assertEquals(2, library.skins.count { it.requiresCore })
        assertEquals(updated, library.entry(old.id))
    }

    @Test fun cancellationAndInvalidTargetsCannotOverwriteUnrelatedFiles() {
        val old = added(operations.install(library, prepare()))
        assertTrue(operations.install(library, prepare("2")) is SkinInstallResult.Conflict)
        operations.discardStage(stage)
        assertGone(stage)
        operations.discardStage(old.fileName)
        operations.discardStage("pet-staging-x/../${old.fileName}")
        assertTrue(operations.install(library, prepare(pkg = "cat"), replaceId = old.id) is SkinInstallResult.Failed)
        assertTrue(operations.install(library, prepare("2"), replaceId = SkinLibrary.BUILTIN_CLASSIC) is SkinInstallResult.Failed)
        assertTrue(old.hasValidModel(dir))
        assertEquals(old, library.entry(old.id))
    }

    @Test fun corruptStageAndMissingPreviewCannotAffectThePreviousSelection() {
        added(operations.install(library, prepare()))
        val before = library
        File(dir, prepare("2")).writeText("invalid zip")
        assertTrue(operations.install(before, stage) is SkinInstallResult.Failed)
        assertGone(stage)
        prepare("2")
        assertTrue(File(dir, "$stage.png").delete())
        assertTrue(operations.install(before, stage) is SkinInstallResult.Failed)
        assertGone(stage)
        assertEquals(before, library)
    }

    @Test fun failedIndexWriteNeverUnlinksTheGoodIndex() {
        val original = library
        val blocked = temp.newFolder("skin-library.json.tmp")
        File(blocked, "not-a-file").writeText("block temporary path")
        assertFalse(writeSkinIndex(index, original.copy(currentSkinId = SkinLibrary.BUILTIN_CLASSIC)))
        assertEquals(original, SkinLibraryCodec.decode(index.readText()))
    }

    @Test fun failedIndexCommitRollsBackNewFilesAndRemoval() {
        val old = added(operations.install(library, prepare()))
        val before = dir.list()!!.toSet()
        val failing = SkinOperations(dir) { false }
        assertTrue(failing.install(library, prepare("2"), replaceId = old.id) is SkinInstallResult.Failed)
        assertFalse(failing.remove(library, old.id))
        assertEquals(before, dir.list()!!.toSet())
        assertEquals(old, library.entry(library.currentSkinId))
        assertTrue(old.hasValidModel(dir))
    }

    @Test fun interruptedCommitKeepsOnlyReferencedCopiesAndCleansOrphanThumbnails() {
        val old = added(operations.install(library, prepare()))
        val orphan = "pet-interrupted.zip"
        File(dir, orphan).writeText("orphan")
        File(dir, "$orphan.png").writeText("preview")
        File(dir, "$stage.png").writeText("preview")
        val marker = File(dir, "pet-staging-1.txn")
        marker.writeText("$orphan\n${old.fileName}\nskin-library.json")
        operations.recover(library)
        assertGone(orphan)
        assertGone(stage)
        assertFalse(marker.exists())
        assertTrue(index.isFile)
        assertTrue(old.hasValidModel(dir))
        assertTrue(File(dir, old.thumbnailPath).isFile)
    }

    @Test fun quotaAndLowDiskLeaveCurrentAloneButUpdateCanReuseItsAllowance() {
        val old = added(operations.install(library, prepare()))
        val before = library
        assertNull(before.withQuota(15))
        assertNull(before.withQuota(4097))
        assertEquals(4096 * MIB, before.withQuota(4096)?.quotaBytes)
        val large = before.editEntry(old.id) { it.copy(sizeBytes = 17 * MIB) }!!
        assertNull(large.withQuota(16))
        val full = before.copy(quotaBytes = before.usedBytes)
        assertTrue(operations.install(full, prepare(pkg = "other")) is SkinInstallResult.Failed)
        val low = SkinOperations(dir, freeBytes = { 0L }) { error("must not commit") }
        assertTrue(low.install(before, prepare("2"), replaceId = old.id) is SkinInstallResult.Failed)
        assertEquals(before, library)
        val updated = added(operations.install(full.copy(quotaBytes = full.usedBytes + 10), prepare("2"), replaceId = old.id))
        assertEquals(old.id, updated.id)
    }

    @Test fun builtinFavoriteSurvivesCanonicalNameRefreshAndCannotBeRenamedOrRemoved() {
        val id = SkinLibrary.BUILTIN_JASMINE
        val favorite = library.editEntry(id) { it.copy(favorite = true) }!!
        assertTrue(writeSkinIndex(index, favorite))
        assertTrue(library.entry(id)!!.favorite)
        assertNull(library.editEntry(id) { it.copy(name = "改名") })
        assertFalse(operations.remove(library, id))
        assertEquals(SkinLibrary.JASMINE_NAME, library.entry(id)!!.name)
    }

    @Test fun removalLeavesOtherArchivesAndSelectionIntactAndRemovingCurrentResetsToJasmine() {
        val a = added(operations.install(library, prepare("1", "")))
        val b = added(operations.install(library, prepare("2", "")))
        val c = added(operations.install(library, prepare("3", "")))
        assertTrue(operations.remove(library, b.id))
        assertGone(b.fileName)
        assertEquals(c.id, library.currentSkinId)
        assertTrue(operations.remove(library, c.id))
        assertGone(c.fileName)
        assertEquals(SkinLibrary.BUILTIN_JASMINE, library.currentSkinId)
        assertTrue(a.hasValidModel(dir))
    }

    @Test fun damagedOrMissingCurrentFallsBackAndCanBeRepairedWithoutChangingId() {
        val old = added(operations.install(library, prepare()))
        File(dir, old.fileName).writeText("damaged")
        val broken = loadSkinLibrary(index, Settings(), true)
        assertNotNull(broken.notice)
        assertEquals(SkinLibrary.BUILTIN_JASMINE, broken.library.currentSkinId)
        assertTrue(operations.install(library, prepare()) is SkinInstallResult.Conflict)
        val repaired = added(operations.install(library, stage, replaceId = old.id))
        assertEquals(old.id, repaired.id)
        assertTrue(File(dir, repaired.fileName).delete())
        val missing = loadSkinLibrary(index, Settings(), true)
        assertNotNull(missing.notice)
        assertEquals(SkinLibrary.BUILTIN_JASMINE, missing.library.currentSkinId)
    }

    @Test fun corruptIndexRecoversExternalArchivesAndPreservesPortableSelection() {
        val a = added(operations.install(library, prepare()))
        val b = added(operations.install(library, prepare(pkg = "other")))
        index.writeText("{bad")
        val recovered = loadSkinLibrary(index, Settings(petModel = a.fileName), false)
        assertNotNull(recovered.notice)
        assertEquals(a.id, recovered.library.currentSkinId)
        assertEquals(b.fileName, recovered.library.entry(b.id)?.fileName)
        val effective = recovered.library.applyTo(Settings(petModel = "dew"), false)
        assertEquals("", effective.petModel)
        assertEquals(a.fileName, effective.importedPet)
        assertEquals(a.fileName, library.applyTo(effective, true).petModel)
    }

    @Test fun migrationRestoresMetadataAndNormalizesThumbnailWithoutErasingAliases() {
        val a = added(operations.install(library, prepare(), displayName = "我的皮肤"))
        val old = library.copy(schemaVersion = 2).editEntry(a.id) {
            it.copy(packageId = "", author = "", version = "", thumbnailPath = "../malicious.png", favorite = true)
        }!!
        assertTrue(writeSkinIndex(index, old))
        assertEquals(a.copy(favorite = true), library.entry(a.id))
        assertEquals(library, migrateSkinLibrary(library, Settings(), dir))
    }
}

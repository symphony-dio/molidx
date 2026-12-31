package com.molidx.overlay

import com.google.gson.JsonParser
import com.molidx.data.SkinEntry
import com.molidx.data.SkinMeta
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SkinExportTest {
    @get:Rule val temp = TemporaryFolder()

    private val entry = SkinEntry(
        id = "private-id", name = "重命名的皮肤", type = SkinEntry.TYPE_LIVE2D, renderModel = "private-render",
        fileName = "private.zip", thumbnailPath = "private.zip.png", favorite = true, contentHash = "private-hash",
        description = "private-note", packageId = "private-package",
    )

    private fun archive(files: Map<String, ByteArray>): File = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.setComment("private-comment")
            for ((path, bytes) in files) {
                zip.putNextEntry(ZipEntry("private-folder/$path").apply { comment = "private-comment" })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun export(source: File): File = temp.newFile().also { file ->
        file.outputStream().use { exportSkin(source, it, entry) }
    }

    @Test fun bothRuntimeModelsRoundTripWithTheirDeclaredAnimationsAndNoAppSidecars() {
        for ((dir, model) in listOf("Live2D" to "Dew", "Jasmine" to "Jasmine")) {
            val runtime = File("../art/$dir/Runtime")
            val files = runtime.walkTopDown().filter { it.isFile }.associate {
                it.relativeTo(runtime).invariantSeparatorsPath to it.readBytes()
            }
            val source = archive(files)
            ModelArchive(source).use { original ->
                assertEquals(SkinMeta(name = model), original.meta)
                assertEquals("private-folder/$model.moc3", original.moc)
                ModelArchive(export(source)).use { copy ->
                    assertEquals(SkinMeta(name = entry.name), copy.meta)
                    assertArrayEquals(original.read(original.moc), copy.read(copy.moc))
                    assertArrayEquals(original.read(original.textures.single()), copy.read(copy.textures.single()))
                    for (key in listOf("FileReferences", "Groups")) {
                        assertEquals(JsonParser.parseString(original.manifest.get(key).toString()),
                            JsonParser.parseString(copy.manifest.get(key).toString()))
                    }
                    for ((path, bytes) in files) {
                        if (path.endsWith(".model3.json")) continue
                        if (path.endsWith("-tracks.json") || path.endsWith("-mesh.json")) {
                            assertThrows(ModelArchiveException::class.java) { copy.read(path) }
                        } else assertArrayEquals(path, bytes, copy.read(path))
                    }
                }
            }
        }
    }

    @Test fun rebuildsNestedDeclarationsAndOnlySharesPublicMetadata() {
        val manifest = """{
            "Version":3, "private":true,
            "Molidx":{"Name":" 原名 ","Author":"作者","Version":"1.2","Description":"介绍","PackageId":"org.pet","Token":"private"},
            "HitAreas":[{"Name":"头","Id":"Head","code":"private"}], "Layout":{"Width":2,"private":4},
            "Groups":[{"Target":"Parameter","Name":"EyeBlink","Ids":["Eye"],"private":true}],
            "FileReferences":{
                "Moc":"a.moc3", "Textures":["a.PNG","a.PNG"], "UserData":"private.userdata3.json",
                "Physics":"missing.physics3.json", "Pose":"pet.pose3.json", "Script":"private.js",
                "Motions":{"Idle":[{"File":"idle.motion3.json","Sound":"private.wav","private":true,"FadeInTime":0.2},
                  {"File":"private.aar"},{"File":"../private.motion3.json"},{"File":"bad.motion3.json"}],
                  "Again":[{"File":"idle.motion3.json"}]},
                "Expressions":[{"File":"joy.exp3.json","Name":"Joy","code":"private"},{"File":"private.js","Name":"Bad"}]
            }}"""
        val files = listOf("pet.pose3.json", "idle.motion3.json", "joy.exp3.json",
            "private.userdata3.json", "private.js", "private.wav", "private.aar", "libCore.so", "extra.motion3.json",
            "extra.png").associateWith { "{}".toByteArray() }
        val modelFiles = files + mapOf(
            "pet.model3.json" to manifest.toByteArray(),
            "a.moc3" to "MOC3".toByteArray(),
            "a.PNG" to byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10),
            "bad.motion3.json" to "{};private()".toByteArray(),
        )
        assertThrows(ModelArchiveException::class.java) {
            export(archive(modelFiles + ("a.PNG" to "renamed script".toByteArray())))
        }
        val source = archive(modelFiles)
        val meta = SkinMeta("原名", "作者", "1.2", "介绍", "org.pet")
        ModelArchive(source).use { assertEquals(meta, it.meta) }
        val result = export(source)
        ZipFile(result).use { zip ->
            assertNull(zip.comment)
            assertTrue(zip.entries().asSequence().none { it.comment != null })
            assertEquals(setOf("model.model3.json", "a.moc3", "a.PNG", "pet.pose3.json", "idle.motion3.json", "joy.exp3.json"),
                zip.entries().asSequence().map { it.name }.toSet())
        }
        ModelArchive(result).use { copy ->
            assertEquals(meta.copy(name = entry.name), copy.meta)
            assertFalse(copy.manifest.toString().contains("private"))
            val refs = copy.manifest.getJSONObject("FileReferences")
            assertFalse(refs.has("Physics"))
            assertEquals(1, refs.getJSONArray("Expressions").length())
            val idle = refs.getJSONObject("Motions").getJSONArray("Idle")
            assertEquals(1, idle.length())
            assertEquals(0.2, idle.getJSONObject(0).getDouble("FadeInTime"), 0.0001)
        }
    }

    @Test fun rejectsOutOfTreeEntriesAndFractionalManifestVersionsBeforeImport() {
        fun files(version: String) = mapOf(
            "skin.model3.json" to """{"Version":$version,"FileReferences":{"Moc":"m.moc3","Textures":["a.png"]}}""".toByteArray(),
            "m.moc3" to byteArrayOf(1), "a.png" to byteArrayOf(1),
        )
        assertThrows(ModelArchiveException::class.java) { ModelArchive(archive(files("3.5"))).close() }
        val escaped = files("3") + ("../ignored.txt" to byteArrayOf(1))
        assertThrows(ModelArchiveException::class.java) { ModelArchive(archive(escaped)).close() }
    }

    @Test fun refusesBuiltinInvalidPathsAndExcessSizeBeforeWriting() {
        val out = ByteArrayOutputStream()
        assertThrows(ModelArchiveException::class.java) {
            exportSkin(temp.newFile(), out, entry.copy(type = SkinEntry.TYPE_BUILTIN))
        }
        for (moc in listOf("..\\a.moc3", "C:/a.moc3", "/a.moc3", "../a.moc3")) {
            val refs = JSONObject().put("Moc", moc).put("Textures", org.json.JSONArray().put("a.png"))
            val root = JSONObject().put("Version", 3).put("FileReferences", refs)
            val source = archive(mapOf("pet.model3.json" to root.toString().toByteArray(),
                moc to byteArrayOf(1), "a.png" to byteArrayOf(2)))
            assertThrows(ModelArchiveException::class.java) { exportSkin(source, out, entry) }
        }
        val huge = archive(mapOf("pet.model3.json" to ByteArray(ModelArchive.MAX_MANIFEST + 1)))
        val failure = assertThrows(ModelArchiveException::class.java) { exportSkin(huge, out, entry) }
        assertTrue(failure.message.orEmpty().contains("256"))
        assertEquals(0, out.size())
    }
}

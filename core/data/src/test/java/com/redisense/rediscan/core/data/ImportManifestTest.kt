package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ImportManifestTest {
    @Test
    fun `manifest round-trips large uri batch without WorkManager Data limit`() {
        val dir = createTempDirectory("import_manifest_test").toFile()
        try {
            val manifestFile = File(dir, "import_manifest.json")
            val uris = List(60) { idx ->
                "file:///data/user/0/com.redisense.rediscan/cache/shared_imports/review_abc/image_$idx/IMG_20261218_$idx.jpg"
            }
            writeImportManifest(manifestFile, uris)

            val loaded = readImportManifestUris(manifestFile.path, fallbackUris = null)
            assertEquals(uris, loaded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `falls back to inputData array when manifest path is missing`() {
        val fallback = arrayOf("content://a", "content://b")
        val loaded = readImportManifestUris(manifestPath = null, fallbackUris = fallback)
        assertEquals(listOf("content://a", "content://b"), loaded)
    }
}

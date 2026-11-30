package com.snowgemm.nexora.packages

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkArchiveAnalyzerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readsNativeAbisWithoutExtractingArchiveContents() {
        val apk = File(temporaryFolder.root, "sample.apk")
        ZipOutputStream(FileOutputStream(apk)).use { zip ->
            listOf(
                "AndroidManifest.xml",
                "lib/arm64-v8a/libgame.so",
                "lib/armeabi-v7a/libcompat.so",
                "assets/data.bin",
                "lib/not-an-abi/readme.txt"
            ).forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }

        assertEquals(
            setOf("arm64-v8a", "armeabi-v7a"),
            ApkArchiveAnalyzer.readNativeAbis(apk)
        )
    }

    @Test
    fun ignoresNonNativeAndMalformedLibraryEntries() {
        assertNull(ApkArchiveAnalyzer.nativeAbiFromEntry("assets/lib/arm64-v8a/libgame.so"))
        assertNull(ApkArchiveAnalyzer.nativeAbiFromEntry("lib/arm64-v8a/README.txt"))
        assertNull(ApkArchiveAnalyzer.nativeAbiFromEntry("lib/../libgame.so"))
        assertEquals(
            "x86_64",
            ApkArchiveAnalyzer.nativeAbiFromEntry("lib/x86_64/libgame.so")
        )
    }
}

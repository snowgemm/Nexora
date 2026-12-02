package com.snowgemm.nexora.packages

import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BedrockSourceSnapshotRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun capturesBaseAndSplitApksWithHashesAndPrivateManifest() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        val repository = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider { source },
            filesDir = filesDir
        )

        val snapshot = repository.capture()

        assertTrue(snapshot.directory.isDirectory)
        assertTrue(snapshot.manifestFile.isFile)
        assertEquals(2, snapshot.artifacts.size)
        assertTrue(File(snapshot.directory, "base.apk").readText().startsWith("base-apk"))
        assertTrue(File(snapshot.directory, "split-001.apk").readText().startsWith("split-apk"))
        assertTrue(snapshot.sourceId.matches(Regex("[a-f0-9]{64}")))
        assertTrue(snapshot.manifestFile.readText().contains("verificationScope"))
        assertTrue(snapshot.manifestFile.readText().contains("no purchase, license"))
    }

    @Test
    fun reusesAnExistingSnapshotOnlyAfterVerifyingItsFiles() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        val repository = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider { source },
            filesDir = filesDir
        )

        val first = repository.capture()
        val second = repository.capture()

        assertEquals(first.sourceId, second.sourceId)
        assertTrue(second.reusedExisting)
        assertEquals(1, File(filesDir, "bedrock/sources").listFiles()!!.count { it.isDirectory })
    }

    @Test
    fun refusesToReuseAnExistingSnapshotAfterItsContentsAreChanged() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        val repository = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider { source },
            filesDir = filesDir
        )

        val first = repository.capture()
        File(first.directory, "base.apk").writeText("modified-content")

        val failure = runCatching { repository.capture() }.exceptionOrNull()

        assertTrue(failure is java.io.IOException)
        assertTrue(File(first.directory, "base.apk").readText() == "modified-content")
    }

    @Test
    fun rejectsUnexpectedPackagesAndMissingBaseApks() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)

        val unexpectedPackage = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider {
                source.copy(packageName = "com.example.fake")
            },
            filesDir = filesDir
        )
        assertTrue(runCatching { unexpectedPackage.capture() }.exceptionOrNull() is java.io.IOException)

        val missingBase = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider {
                source.copy(artifacts = listOf(source.artifacts.last()))
            },
            filesDir = filesDir
        )
        assertTrue(runCatching { missingBase.capture() }.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun rejectsDuplicateSplitNamesAndMissingSignerMetadata() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        val duplicateSplit = source.copy(
            artifacts = source.artifacts + source.artifacts.last().copy(
                sourceFile = File(temporaryFolder.root, "extra.apk").apply { writeText("extra-apk") }
            )
        )
        val duplicateSplitRepository = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider { duplicateSplit },
            filesDir = filesDir
        )
        assertTrue(runCatching { duplicateSplitRepository.capture() }.exceptionOrNull() is java.io.IOException)

        val noSignerRepository = BedrockSourceSnapshotRepository(
            sourceProvider = InstalledBedrockSourceProvider {
                source.copy(currentSignerSha256 = emptySet())
            },
            filesDir = filesDir
        )
        assertTrue(runCatching { noSignerRepository.capture() }.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun refusesToCommitWhenInstalledPackageChangesDuringCopy() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        var reads = 0
        val provider = InstalledBedrockSourceProvider {
            reads += 1
            if (reads == 1) source else source.copy(versionCode = source.versionCode + 1)
        }

        val repository = BedrockSourceSnapshotRepository(provider, filesDir)
        val failure = runCatching { repository.capture() }.exceptionOrNull()

        assertTrue(failure is java.io.IOException)
        val sourcesDirectory = File(filesDir, "bedrock/sources")
        assertTrue(sourcesDirectory.listFiles().orEmpty().none { it.name.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test
    fun cancellationRemovesStagingFilesAndNeverPublishesAPartialSnapshot() {
        val filesDir = temporaryFolder.newFolder("files")
        val source = createSource(filesDir)
        var checks = 0
        val repository = BedrockSourceSnapshotRepository(
            InstalledBedrockSourceProvider { source },
            filesDir
        )

        val failure = runCatching {
            repository.capture(
                cancellationCheck = {
                    checks += 1
                    if (checks > 3) throw CancellationException("test cancellation")
                }
            )
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        val sourcesDirectory = File(filesDir, "bedrock/sources")
        assertTrue(sourcesDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun differentInstalledBytesProduceDifferentContentAddressedIds() {
        val filesDir = temporaryFolder.newFolder("files")
        val firstSource = createSource(filesDir)
        val first = BedrockSourceSnapshotRepository(
            InstalledBedrockSourceProvider { firstSource },
            filesDir
        ).capture()

        val secondSource = createSource(filesDir, baseContent = "base-apk-v2")
        val second = BedrockSourceSnapshotRepository(
            InstalledBedrockSourceProvider { secondSource },
            filesDir
        ).capture()

        assertNotEquals(first.sourceId, second.sourceId)
        assertTrue(first.directory.isDirectory)
        assertTrue(second.directory.isDirectory)
    }

    private fun createSource(
        parent: File,
        baseContent: String = "base-apk-content",
        splitContent: String = "split-apk-content"
    ): InstalledBedrockSource {
        val sourceDirectory = File(parent, "installed-source").apply { mkdirs() }
        val base = File(sourceDirectory, "base.apk").apply { writeText(baseContent) }
        val split = File(sourceDirectory, "split-config-arm64.apk").apply { writeText(splitContent) }
        return InstalledBedrockSource(
            packageName = BedrockInstallationDetector.PACKAGE_NAME,
            versionName = "test-version",
            versionCode = 123L,
            lastUpdateTime = 1_700_000_000_000L,
            currentSignerSha256 = setOf("A".repeat(64)),
            artifacts = listOf(
                BedrockSourceInputArtifact(null, base),
                BedrockSourceInputArtifact("config.arm64_v8a", split)
            )
        )
    }
}

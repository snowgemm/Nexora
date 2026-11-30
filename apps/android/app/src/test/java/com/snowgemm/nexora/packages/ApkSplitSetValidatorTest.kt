package com.snowgemm.nexora.packages

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkSplitSetValidatorTest {
    private val defaultSigner = setOf("AA11")
    private val deviceAbis = setOf("arm64-v8a")

    @Test
    fun acceptsOneBaseWithUniqueFeatureAndConfigurationSplits() {
        val result = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact("feature.apk", "feature_worlds", feature = true),
                artifact("abi.apk", "config.arm64_v8a", feature = false, configFor = "base")
            ),
            deviceAbis
        )

        assertTrue(result.isConsistent)
        assertTrue(result.formatSummary().contains("configuration"))
    }

    @Test
    fun rejectsMissingOrMultipleBaseApks() {
        val missingBase = ApkSplitSetValidator.validate(
            listOf(artifact("feature.apk", "feature", feature = true)),
            deviceAbis
        )
        assertFalse(missingBase.isConsistent)

        val multipleBases = ApkSplitSetValidator.validate(
            listOf(artifact("one.apk", null), artifact("two.apk", null, digest = "BB22")),
            deviceAbis
        )
        assertFalse(multipleBases.isConsistent)
    }

    @Test
    fun rejectsDuplicateSplitNamesAndDuplicateFileContent() {
        val duplicateSplit = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact("feature-a.apk", "feature", feature = true),
                artifact("feature-b.apk", "feature", feature = true, digest = "CC33")
            ),
            deviceAbis
        )
        assertFalse(duplicateSplit.isConsistent)

        val duplicateFile = ApkSplitSetValidator.validate(
            listOf(
                artifact("base-copy.apk", null, digest = "AA11"),
                artifact("same.apk", "config", digest = "AA11")
            ),
            deviceAbis
        )
        assertFalse(duplicateFile.isConsistent)
    }

    @Test
    fun rejectsConfigurationSplitsThatTargetAnUnknownSplit() {
        val result = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact(
                    "config.apk",
                    "config.arm64_v8a",
                    feature = false,
                    configFor = "missing_feature"
                )
            ),
            deviceAbis
        )
        assertFalse(result.isConsistent)
    }

    @Test
    fun rejectsFeatureSplitsWithConfigurationTargets() {
        val result = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact(
                    "feature.apk",
                    "feature_worlds",
                    feature = true,
                    configFor = "base"
                )
            ),
            deviceAbis
        )
        assertFalse(result.isConsistent)
    }

    @Test
    fun rejectsPackageVersionAndSignerMismatches() {
        val packageMismatch = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact("other.apk", "feature", packageName = "com.other")
            ),
            deviceAbis
        )
        assertFalse(packageMismatch.isConsistent)

        val versionMismatch = ApkSplitSetValidator.validate(
            listOf(artifact("base.apk", null), artifact("new.apk", "feature", version = 19)),
            deviceAbis
        )
        assertFalse(versionMismatch.isConsistent)

        val signerMismatch = ApkSplitSetValidator.validate(
            listOf(
                artifact("base.apk", null),
                artifact("other-signer.apk", "feature", signer = setOf("BB22"))
            ),
            deviceAbis
        )
        assertFalse(signerMismatch.isConsistent)
    }

    private fun artifact(
        displayName: String,
        split: String?,
        feature: Boolean? = null,
        configFor: String? = null,
        packageName: String = "com.example.game",
        version: Long = 17,
        signer: Set<String> = defaultSigner,
        digest: String = displayName.hashCode().toUInt().toString(16)
    ) = ApkSplitArtifact(
        displayName = displayName,
        packageName = packageName,
        versionCode = version,
        splitName = split,
        configForSplit = configFor,
        isFeatureSplit = feature,
        currentSignerSha256 = signer,
        fileSha256 = digest,
        fileSizeBytes = 1024L,
        nativeAbis = if (displayName == "abi.apk") setOf("arm64-v8a") else emptySet(),
        signatureVerification = ApkSignatureVerification.UNAVAILABLE_ON_THIS_ANDROID_VERSION
    )
}

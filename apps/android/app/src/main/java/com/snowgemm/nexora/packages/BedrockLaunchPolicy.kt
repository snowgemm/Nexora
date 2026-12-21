package com.snowgemm.nexora.packages

internal data class BedrockLaunchCandidate(
    val packageName: String,
    val className: String?,
    val exported: Boolean,
    val enabled: Boolean
)

internal sealed interface BedrockLaunchDecision {
    data class Launchable(val activityName: String) : BedrockLaunchDecision
    object NoActivity : BedrockLaunchDecision
    object WrongPackage : BedrockLaunchDecision
    object NotExported : BedrockLaunchDecision
    object Disabled : BedrockLaunchDecision
}

/** Pure validation for the activity Android resolved for Minecraft's launcher intent. */
internal object BedrockLaunchPolicy {
    fun evaluate(
        expectedPackageName: String,
        candidate: BedrockLaunchCandidate?
    ): BedrockLaunchDecision {
        if (candidate == null || candidate.className.isNullOrBlank()) {
            return BedrockLaunchDecision.NoActivity
        }
        if (candidate.packageName != expectedPackageName) {
            return BedrockLaunchDecision.WrongPackage
        }
        if (!candidate.exported) return BedrockLaunchDecision.NotExported
        if (!candidate.enabled) return BedrockLaunchDecision.Disabled
        return BedrockLaunchDecision.Launchable(candidate.className)
    }
}

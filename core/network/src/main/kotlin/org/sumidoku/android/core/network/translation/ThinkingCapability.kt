package org.sumidoku.android.core.network.translation

/**
 * Protocol candidates filtered by persisted models.dev metadata and efforts rejected by the real
 * provider. Model names are deliberately NOT used to guess capabilities.
 */
object ThinkingCapability {
    private val budgetLengths = listOf(
        ThinkingLength.AUTO,
        ThinkingLength.LOW,
        ThinkingLength.MEDIUM,
        ThinkingLength.HIGH,
        ThinkingLength.XHIGH,
    )

    private val responsesLengths = listOf(
        ThinkingLength.MINIMAL,
        ThinkingLength.LOW,
        ThinkingLength.MEDIUM,
        ThinkingLength.HIGH,
        ThinkingLength.XHIGH,
        ThinkingLength.MAX,
    )

    fun supportedLengths(
        format: ProviderFormat,
        capability: ModelThinkingCapability = ModelThinkingCapability(),
        rejectedEfforts: Set<String> = emptySet(),
    ): List<ThinkingLength> {
        if (capability.reasoning == false) return emptyList()
        val candidates = when (format) {
            ProviderFormat.Gemini -> budgetLengths
            ProviderFormat.OpenAICompatible, ProviderFormat.OpenAIResponses -> {
                // A non-empty directory effort list is authoritative. AUTO sends no explicit effort.
                val named = if (capability.efforts.isEmpty()) {
                    if (format == ProviderFormat.OpenAICompatible) budgetLengths - ThinkingLength.AUTO
                    else responsesLengths
                } else {
                    responsesLengths.filter { it.prefValue in capability.efforts }
                }
                listOf(ThinkingLength.AUTO) + named
            }
        }
        return candidates.filter { length ->
            val effort = length.openAiEffort()
            effort == null || effort !in rejectedEfforts
        }
    }

    /** A known Responses effort set without `none` cannot disable reasoning; runtime rejection teaches the same. */
    fun alwaysThinks(
        format: ProviderFormat,
        capability: ModelThinkingCapability,
        rejectedEfforts: Set<String>,
    ): Boolean = format == ProviderFormat.OpenAIResponses && capability.reasoning != false &&
        ("none" in rejectedEfforts || capability.efforts.isNotEmpty() && "none" !in capability.efforts)
}

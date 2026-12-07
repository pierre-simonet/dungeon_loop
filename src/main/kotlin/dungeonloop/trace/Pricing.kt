package dungeonloop.trace

import dungeonloop.llm.Usage

/** USD per million tokens. */
data class ModelPrice(val inputPerMTok: Double, val outputPerMTok: Double)

/**
 * Estimates the cost of a call. Cache writes cost 1.25x the input price and cache reads 0.1x
 * (5-minute cache, Anthropic's published multipliers).
 */
class PriceTable(
    private val prices: Map<String, ModelPrice>,
    private val cacheWriteMultiplier: Double = 1.25,
    private val cacheReadMultiplier: Double = 0.1,
) {
    /** null when the model has no configured price. */
    fun cost(model: String, usage: Usage): Double? {
        val price = prices[model] ?: return null
        val inputUsd = usage.inputTokens * price.inputPerMTok +
            usage.cacheCreationInputTokens * price.inputPerMTok * cacheWriteMultiplier +
            usage.cacheReadInputTokens * price.inputPerMTok * cacheReadMultiplier
        return (inputUsd + usage.outputTokens * price.outputPerMTok) / 1_000_000.0
    }
}

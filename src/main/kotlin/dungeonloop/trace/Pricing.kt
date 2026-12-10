package dungeonloop.trace

import dungeonloop.llm.Usage

/**
 * USD per million tokens. A null cache price is derived from [inputPerMTok] (see [PriceTable]);
 * set it when the model's published cache price differs from the standard multiplier.
 */
data class ModelPrice(
    val inputPerMTok: Double,
    val outputPerMTok: Double,
    val cacheReadPerMTok: Double? = null,
    val cacheWritePerMTok: Double? = null,
)

/**
 * Estimates the cost of a call. A model's explicit cache prices win; when one is not set it is
 * derived from the input price: cache writes cost 1.25x (5-minute TTL) and cache reads 0.1x
 * (Anthropic's standard multipliers; some models, e.g. Sonnet 5.5, read cheaper than that).
 */
class PriceTable(
    private val prices: Map<String, ModelPrice>,
    private val cacheWriteMultiplier: Double = 1.25,
    private val cacheReadMultiplier: Double = 0.1,
) {
    /** null when the model has no configured price. */
    fun cost(model: String, usage: Usage): Double? {
        val price = prices[model] ?: return null
        val cacheWritePerMTok = price.cacheWritePerMTok ?: (price.inputPerMTok * cacheWriteMultiplier)
        val cacheReadPerMTok = price.cacheReadPerMTok ?: (price.inputPerMTok * cacheReadMultiplier)
        val inputUsd = usage.inputTokens * price.inputPerMTok +
            usage.cacheCreationInputTokens * cacheWritePerMTok +
            usage.cacheReadInputTokens * cacheReadPerMTok
        return (inputUsd + usage.outputTokens * price.outputPerMTok) / 1_000_000.0
    }
}

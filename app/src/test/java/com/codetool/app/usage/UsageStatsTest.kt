package com.codetool.app.usage

import org.junit.Assert.assertEquals
import org.junit.Test

class UsageStatsTest {

    @Test fun formatsNumbersAndPercentAndCost() {
        assertEquals("0", UsageStatsManager.formatNumber(0))
        assertEquals("1,234,567", UsageStatsManager.formatNumber(1_234_567))
        assertEquals("98.83%", UsageStatsManager.formatPercent(98.834))
        assertEquals("\$0.00", UsageStatsManager.formatCost(0.0))
        assertEquals("\$0.0012", UsageStatsManager.formatCost(0.0012))
        assertEquals("\$12.30", UsageStatsManager.formatCost(12.3))
        assertEquals("\$0.00（未配置价格）", UsageStatsManager.formatCostWithHint(0.0))
        assertEquals("\$12.30", UsageStatsManager.formatCostWithHint(12.3))
    }

    @Test fun modelUsageCacheHitRateAndTotals() {
        val m = UsageStatsManager.ModelUsage(
            provider = "openlux",
            model = "deepseek-v4.1-flash-1214",
            variant = "high",
            steps = 10,
            inputTokens = 40,
            outputTokens = 10,
            reasoningTokens = 5,
            cacheReadTokens = 60,
            cacheWriteTokens = 0,
            cost = 0.5,
        )
        assertEquals(60.0, m.cachedInputPercent, 0.0001)
        assertEquals(115L, m.totalTokens)

        val zero = m.copy(inputTokens = 0, cacheReadTokens = 0, cacheWriteTokens = 0)
        assertEquals(0.0, zero.cachedInputPercent, 0.0001)
    }

    @Test fun summaryAggregatesAcrossModels() {
        val a = UsageStatsManager.ModelUsage("p", "m1", "high", 2, 10, 5, 1, 30, 2, 0.25)
        val b = UsageStatsManager.ModelUsage("p", "m2", "", 3, 20, 6, 0, 10, 0, 0.5)
        val s = UsageStatsManager.UsageSummary(UsageStatsManager.SOURCE_OPENCODE, listOf(a, b), true)
        assertEquals(5L, s.steps)
        assertEquals(30L, s.inputTokens)
        assertEquals(11L, s.outputTokens)
        assertEquals(1L, s.reasoningTokens)
        assertEquals(40L, s.cacheReadTokens)
        assertEquals(2L, s.cacheWriteTokens)
        assertEquals(84L, s.totalTokens)
        assertEquals(40.0 * 100 / 72.0, s.cachedInputPercent, 0.0001)
        assertEquals(0.75, s.cost, 0.0001)
    }
}

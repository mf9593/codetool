package com.codetool.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextPresetTest {

    @Test fun presetValuesArePowersOfTwoWithUppercaseLabels() {
        assertEquals(
            listOf("64K", "128K", "256K", "512K", "1M"),
            AiModelManager.CONTEXT_PRESETS.map { it.first },
        )
        assertEquals(
            listOf(65536, 131072, 262144, 524288, 1048576),
            AiModelManager.CONTEXT_PRESETS.map { it.second },
        )
    }

    @Test fun parseSupportsNumbersAndKMSuffix() {
        assertEquals(131072, AiModelManager.parseContextLengthInput("131072"))
        assertEquals(65536, AiModelManager.parseContextLengthInput("64k"))
        assertEquals(131072, AiModelManager.parseContextLengthInput("128K"))
        assertEquals(1048576, AiModelManager.parseContextLengthInput("1m"))
        assertEquals(1048576, AiModelManager.parseContextLengthInput(" 1M "))
    }

    @Test fun invalidInputReturnsNull() {
        assertNull(AiModelManager.parseContextLengthInput(""))
        assertNull(AiModelManager.parseContextLengthInput("abc"))
    }
}

package com.codetool.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomHeadersTest {

    @Test fun parseEmptyReturnsEmpty() {
        assertEquals(emptyMap<String, String>(), AiModelManager.parseCustomHeaders(""))
        assertEquals(emptyMap<String, String>(), AiModelManager.parseCustomHeaders("  \n # comment\n"))
    }

    @Test fun parseLinesSupportsColonAndEqualsAndPreservesOrder() {
        val h = AiModelManager.parseCustomHeaders(
            "APP-Code: APP-ac6b9e8d\n" +
                "X-Trace-Id=abc:123\n" +
                "# ignored\n" +
                "  Authorization :  Bearer sk-test  \n"
        )
        assertEquals(listOf("APP-Code", "X-Trace-Id", "Authorization"), h.keys.toList())
        assertEquals("APP-ac6b9e8d", h["APP-Code"])
        assertEquals("abc:123", h["X-Trace-Id"])
        assertEquals("Bearer sk-test", h["Authorization"])
    }

    @Test fun parseSkipsInvalidHeaderNames() {
        val h = AiModelManager.parseCustomHeaders(
            "Bad Header: value\n" +
                ": no-name\n" +
                "Good-Header: ok\n"
        )
        assertEquals(mapOf("Good-Header" to "ok"), h)
    }
}

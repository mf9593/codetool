package com.codetool.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 容器 → App 通知请求的解析回归测试。
 * 协议由 `assets/scripts/opencode-notify.ts` 产生；这里只校验「什么该通知、什么该丢」，
 * 不需要 Android 环境（org.json 用真实实现，见 app/build.gradle.kts 的 test 依赖）。
 */
class AiNotifyPayloadTest {

    private val now = 1_800_000_000_000L

    private fun body(
        kind: String = "done",
        id: String = "1700000000000-ab12cd",
        at: Long = now - 1_000,
        text: String = "改好了，已通过测试",
        cwd: String = "/root/project/codetool",
        model: String = "anthropic/claude-sonnet-5-5",
    ) = """{"id":"$id","kind":"$kind","at":$at,"session":"ses_abc",
        "cwd":"$cwd","model":"$model","text":"$text"}"""

    @Test
    fun parse_done_keepsFieldsAndProjectName() {
        val p = AiNotifyPayload.parse(body(), now)!!
        assertEquals("1700000000000-ab12cd", p.id)
        assertEquals(AiNotifyPayload.Kind.DONE, p.kind)
        assertEquals("ses_abc", p.session)
        assertEquals("codetool", p.project)
        assertEquals("anthropic/claude-sonnet-5-5", p.model)
        assertEquals("改好了，已通过测试", p.text)
        assertEquals("ses_abc|DONE", p.dedupeKey)
    }

    @Test
    fun parse_failedKindAndTrailingSlashCwd() {
        val p = AiNotifyPayload.parse(
            body(kind = "failed", cwd = "/root/project/demo/", text = "错误：401"), now
        )!!
        assertEquals(AiNotifyPayload.Kind.FAILED, p.kind)
        assertEquals("demo", p.project)
        assertTrue(p.text.startsWith("错误："))
    }

    @Test
    fun parse_rejectsUnknownKindInvalidJsonAndMissingId() {
        assertNull(AiNotifyPayload.parse(body(kind = "attention"), now))
        assertNull(AiNotifyPayload.parse("{not json", now))
        assertNull(AiNotifyPayload.parse(body(id = ""), now))
        // session/cwd 缺失也要能通知（退化为「终端」）
        val p = AiNotifyPayload.parse(
            """{"id":"x1","kind":"done","at":$now}""", now
        )!!
        assertEquals("终端", p.project)
        assertEquals("", p.model)
    }

    @Test
    fun parse_dropsStaleRequests() {
        val stale = body(at = now - AiNotifyPayload.STALE_MS - 1)
        assertNull(AiNotifyPayload.parse(stale, now))
        // 边界内仍然通知
        val fresh = body(at = now - AiNotifyPayload.STALE_MS + 1_000)
        assertEquals("1700000000000-ab12cd", AiNotifyPayload.parse(fresh, now)!!.id)
    }

    @Test
    fun parse_sourceDefaultsToEventAndRecognizesModel() {
        assertEquals(
            AiNotifyPayload.Source.EVENT,
            AiNotifyPayload.parse(body(), now)!!.source
        )
        val model = """{"id":"m1","kind":"done","at":$now,"text":"模型写的总结","source":"model"}"""
        val p = AiNotifyPayload.parse(model, now)!!
        assertEquals(AiNotifyPayload.Source.MODEL, p.source)
        assertEquals("模型写的总结", p.text)
    }

    @Test
    fun parse_truncatesOverlongText() {
        val long = "字".repeat(2_000)
        val p = AiNotifyPayload.parse(body(text = long), now)!!
        assertEquals(AiNotifyPayload.MAX_TEXT, p.text.length)
    }
}

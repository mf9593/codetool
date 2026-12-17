package com.codetool.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 混合通知（事件兜底 + 模型总结合并）的纯决策测试。 */
class NotifyPlannerTest {

    private val now = 1_800_000_000_000L

    private fun payload(
        kind: AiNotifyPayload.Kind = AiNotifyPayload.Kind.DONE,
        source: AiNotifyPayload.Source = AiNotifyPayload.Source.EVENT,
        text: String = "改好了，测试通过",
        cwd: String = "/root/projects/demo",
        session: String = "ses_abc",
        model: String = "anthropic/claude-sonnet-5-5",
    ) = AiNotifyPayload(
        id = "req-1", kind = kind, session = session, cwd = cwd,
        model = model, text = text, at = now, source = source,
    )

    private fun push(text: String = "修了 3 个 bug，单测全过", at: Long = now) =
        NotifyPlanner.ModelPush(at, text, "anthropic/claude-sonnet-5-5", "demo")

    @Test
    fun modelPush_usesItsOwnTextAndProjectId() {
        val p = payload(source = AiNotifyPayload.Source.MODEL, text = "构建完成，58.1MB")
        val plan = NotifyPlanner.plan(p, null, now)
        assertEquals("opencode 已完成", plan.title)
        assertEquals("构建完成，58.1MB", plan.body)
        assertEquals("demo · anthropic/claude-sonnet-5-5", plan.subText)
        assertEquals(NotifyPlanner.notificationId("demo"), plan.id)
    }

    @Test
    fun eventDone_mergesRecentModelSummaryIntoSameNotification() {
        val p = payload(text = "最后一段自动回答")
        val plan = NotifyPlanner.plan(p, push(), now + 5_000)
        // 同一条通知：不会因为模型先推过就再弹一条
        assertEquals(NotifyPlanner.notificationId("demo"), plan.id)
        assertEquals("opencode 已完成", plan.title)
        // 正文以模型总结为准
        assertEquals("修了 3 个 bug，单测全过", plan.body)
    }

    @Test
    fun eventDone_withoutModelPush_usesEventText() {
        val plan = NotifyPlanner.plan(payload(text = "最后一段自动回答"), null, now)
        assertEquals("最后一段自动回答", plan.body)
    }

    @Test
    fun eventDone_ignoresExpiredModelPush() {
        val old = push(at = now - NotifyPlanner.MODEL_TEXT_TTL_MS - 1)
        val plan = NotifyPlanner.plan(payload(text = "新的自动回答"), old, now)
        assertEquals("新的自动回答", plan.body)
    }

    @Test
    fun eventFailed_overridesModelSummaryButKeepsSameNotification() {
        val p = payload(kind = AiNotifyPayload.Kind.FAILED, text = "错误：401")
        val plan = NotifyPlanner.plan(p, push(), now + 1_000)
        assertEquals(NotifyPlanner.notificationId("demo"), plan.id)
        assertEquals("opencode 执行失败", plan.title)
        assertEquals("错误：401", plan.body)
    }

    @Test
    fun sameProjectNameMergesEvenIfCwdDiffers() {
        // 插件给项目根、MCP 可能给子目录：按目录名合并，避免弹两条
        val event = payload(cwd = "/root/projects/demo")
        val plan = NotifyPlanner.plan(event, push(), now)
        assertEquals(NotifyPlanner.notificationId("demo"), plan.id)
        assertEquals("修了 3 个 bug，单测全过", plan.body)
    }

    @Test
    fun differentProjectsGetDifferentNotificationIds() {
        val a = NotifyPlanner.notificationId(NotifyPlanner.projectKey(payload(cwd = "/root/a")))
        val b = NotifyPlanner.notificationId(NotifyPlanner.projectKey(payload(cwd = "/root/b")))
        assertNotEquals(a, b)
    }

    @Test
    fun emptyTextFallsBackToDefaults() {
        val done = NotifyPlanner.plan(
            payload(text = ""), null, now
        )
        assertEquals("这一轮已结束，点此回到终端。", done.body)
        val failed = NotifyPlanner.plan(
            payload(kind = AiNotifyPayload.Kind.FAILED, text = ""), null, now
        )
        assertEquals("执行失败，点此查看终端输出。", failed.body)
    }
}

package com.codetool.app.ai

import org.json.JSONObject

/**
 * 容器内写来的「任务完成」请求（`/usr/share/tawc/notify/requests/<id>.json`）。
 *
 * 有两个来源：
 * - `event`：opencode 插件在每轮执行结束时自动写（保底，一定触发）；
 * - `model`：模型主动调 MCP `notify_user` 写（文案增强，可写更贴切的总结）。
 *
 * 纯数据 + 纯函数解析，不碰 Android API，便于 JVM 单元测试。
 */
data class AiNotifyPayload(
    val id: String,
    val kind: Kind,
    val session: String,
    val cwd: String,
    val model: String,
    val text: String,
    val at: Long,
    val source: Source,
) {
    enum class Kind { DONE, FAILED }

    /** 请求来源：事件驱动（插件） / 模型主动（MCP notify_user）。 */
    enum class Source { EVENT, MODEL }

    companion object {
        /** 通知正文上限（插件侧也是 600，App 侧再兜一次防超长/异常文件）。 */
        const val MAX_TEXT = 600
        /** 请求超过该时间视为过期：App 进程被杀期间堆积的旧通知不再打扰用户。 */
        const val STALE_MS = 10 * 60_000L

        /**
         * 解析请求 JSON。格式不对 / kind 未知 / 缺 id 一律返回 null（静默丢弃，不弹错误通知）。
         * [now] 由调用方传入，便于测试过期逻辑。
         */
        fun parse(json: String, now: Long): AiNotifyPayload? {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val kind = when (o.optString("kind")) {
                "done" -> Kind.DONE
                "failed" -> Kind.FAILED
                else -> return null
            }
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val at = o.optLong("at", 0L)
            if (at > 0 && now - at > STALE_MS) return null
            val source = if (o.optString("source") == "model") Source.MODEL else Source.EVENT
            return AiNotifyPayload(
                id = id,
                kind = kind,
                session = o.optString("session").take(80),
                cwd = o.optString("cwd").take(300),
                model = o.optString("model").take(120),
                text = o.optString("text").trim().take(MAX_TEXT),
                at = at,
                source = source,
            )
        }
    }

    /** 去重键：TUI 里 succeeded / idle 可能前后脚都到，按「会话 + 类型」2 秒内只提醒一次。 */
    val dedupeKey: String get() = "$session|$kind"

    /** 项目目录名（通知副标题用；cwd 为空时回退「终端」）。 */
    val project: String
        get() = cwd.trimEnd('/').substringAfterLast('/').ifEmpty { "终端" }
}

package com.codetool.app.ai

/**
 * 混合通知的纯决策部分（不碰 Android API，可单测）：
 * 事件驱动（保底）+ 模型主动推送（文案增强）如何合并成**同一条**通知。
 *
 * 规则：
 * - 通知 id 按项目（cwd）稳定，所以模型先推的总结和随后的事件通知是「更新同一条」，不会刷两条；
 * - 事件完成时，若本项目的模型总结还在有效期内，正文用模型的（更贴切），否则用事件里的最后一段回答；
 * - 事件失败永远以失败信息为准（模型可能只写了「已完成」）；
 * - 模型文案只在一个时间窗口内被复用，避免下一轮没调工具时还显示上一轮的旧总结。
 */
object NotifyPlanner {

    /** 模型总结的复用窗口：超过则不再用于后续事件通知。 */
    const val MODEL_TEXT_TTL_MS = 15 * 60_000L

    /** 模型主动推送的最近一条（按项目）。 */
    data class ModelPush(
        val at: Long,
        val text: String,
        val model: String,
        val project: String,
    )

    /** 最终要展示的通知内容。 */
    data class Plan(
        val id: Int,
        val title: String,
        val body: String,
        val subText: String,
    )

    /** 通知 id：按项目稳定（同一项目的事件 / 模型推送更新同一条）。 */
    fun notificationId(projectKey: String): Int {
        var h = 0x41494E54   // "AINT"，与日志/其它通知 id 区分
        for (c in projectKey) h = h * 31 + c.code
        return h
    }

    /**
     * 项目键用**目录名**（不是完整 cwd）：插件给的是会话项目根，MCP 的 cwd 可能略有差异
     * （子目录 / 软链），用完整路径会让模型的总结与事件通知合并失败、弹出两条。
     * 目录名冲突的场景（同时开两个同名项目）在手机上极少，换来的是稳定合并。
     */
    fun projectKey(p: AiNotifyPayload): String =
        if (p.cwd.isNotBlank()) p.project else p.session.ifEmpty { "default" }

    fun plan(p: AiNotifyPayload, modelPush: ModelPush?, now: Long): Plan {
        val key = projectKey(p)
        val id = notificationId(key)
        val model = p.model.ifEmpty { modelPush?.model.orEmpty() }
        val sub = p.project + if (model.isNotEmpty()) " · $model" else ""

        if (p.source == AiNotifyPayload.Source.MODEL) {
            return Plan(
                id = id,
                title = "opencode 已完成",
                body = p.text.ifEmpty { "这一轮已结束，点此回到终端。" },
                subText = sub,
            )
        }

        // 失败优先：模型文案可能只是「已完成」，不能盖掉真实错误
        if (p.kind == AiNotifyPayload.Kind.FAILED) {
            return Plan(
                id = id,
                title = "opencode 执行失败",
                body = p.text.ifEmpty { "执行失败，点此查看终端输出。" },
                subText = sub,
            )
        }

        val freshPush = modelPush?.takeIf { now - it.at in 0..MODEL_TEXT_TTL_MS }
        return Plan(
            id = id,
            title = "opencode 已完成",
            body = freshPush?.text?.ifEmpty { null }
                ?: p.text.ifEmpty { "这一轮已结束，点此回到终端。" },
            subText = sub,
        )
    }
}

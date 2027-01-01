package com.codetool.app.usage

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.codetool.app.ai.AiModelManager
import com.codetool.app.runtime.RootfsManager
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 本地用量统计（兼容 opencode 与 mimocode）：
 * - opencode：root/.local/share/opencode/opencode.db 的 session_message 表
 *   （assistant 消息 data 里 model.providerID/id/variant、tokens.*、cost，time_created 毫秒）
 * - mimocode：root/.local/share/mimocode/mimocode.db 的 message 表
 *   （assistant 消息 data 里 providerID/modelID/variant、tokens.*、cost，time_created 毫秒）
 *
 * 只读打开数据库，不修改 CLI 数据。统计包含主会话与子任务的全部 assistant 步。
 * 必须在 IO 线程调用 [query]。
 */
object UsageStatsManager {

    const val SOURCE_OPENCODE = "opencode"
    const val SOURCE_MIMO = "mimo"

    data class ModelUsage(
        val provider: String,
        val model: String,
        val variant: String,
        val steps: Int,
        val inputTokens: Long,
        val outputTokens: Long,
        val reasoningTokens: Long,
        val cacheReadTokens: Long,
        val cacheWriteTokens: Long,
        val cost: Double,
        /** 展示用服务商名称：跟随 AI 模型页所选服务商的 label（如 aliyun→阿里云），未知时回退 provider id。 */
        val providerLabel: String = "",
    ) {
        val totalTokens: Long
            get() = inputTokens + outputTokens + reasoningTokens + cacheReadTokens + cacheWriteTokens

        /** 缓存命中率：cache.read / (未缓存 input + cache.read + cache.write)。 */
        val cachedInputPercent: Double
            get() {
                val denom = inputTokens + cacheReadTokens + cacheWriteTokens
                return if (denom > 0) cacheReadTokens * 100.0 / denom else 0.0
            }
    }

    data class UsageSummary(
        val source: String,
        val models: List<ModelUsage>,
        val available: Boolean,
        val message: String = "",
    ) {
        val steps: Long get() = models.sumOf { it.steps.toLong() }
        val inputTokens: Long get() = models.sumOf { it.inputTokens }
        val outputTokens: Long get() = models.sumOf { it.outputTokens }
        val reasoningTokens: Long get() = models.sumOf { it.reasoningTokens }
        val cacheReadTokens: Long get() = models.sumOf { it.cacheReadTokens }
        val cacheWriteTokens: Long get() = models.sumOf { it.cacheWriteTokens }
        val cost: Double get() = models.sumOf { it.cost }
        val totalTokens: Long
            get() = inputTokens + outputTokens + reasoningTokens + cacheReadTokens + cacheWriteTokens
        val cachedInputPercent: Double
            get() {
                val denom = inputTokens + cacheReadTokens + cacheWriteTokens
                return if (denom > 0) cacheReadTokens * 100.0 / denom else 0.0
            }
    }

    private const val DOLLAR = "\$"

    /**
     * 查询指定来源在 [fromMs, toMs) 时间段内的用量（本地时区毫秒时间戳）。
     * 返回 available=false + message 时表示数据库不存在/读取失败。
     */
    fun query(ctx: Context, source: String, fromMs: Long, toMs: Long): UsageSummary {
        val appCtx = ctx.applicationContext
        val root = RootfsManager.get(appCtx).containerRoot
        val rel = if (source == SOURCE_OPENCODE) {
            "root/.local/share/opencode/opencode.db"
        } else {
            "root/.local/share/mimocode/mimocode.db"
        }
        val dbFile = File(root, rel)
        val cliName = if (source == SOURCE_OPENCODE) "opencode" else "mimocode"
        if (!dbFile.isFile) {
            return UsageSummary(source, emptyList(), false, "未找到 $cliName 数据库（先用一次 $cliName 生成记录后再查询）")
        }
        val db = try {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        } catch (e: Exception) {
            return UsageSummary(source, emptyList(), false, "打开 $cliName 数据库失败：${e.message ?: "未知错误"}")
        }
        return try {
            // 数据库可能被正在运行的 CLI 占用，设置等待超时避免立刻失败
            runCatching { db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() } }
            val rows = if (source == SOURCE_OPENCODE) {
                try {
                    queryOpencode(db, fromMs, toMs)
                } catch (e: Exception) {
                    // 旧系统 SQLite 可能不带 JSON1：退回按 session_v2 会话汇总
                    queryOpencodeFallback(db, fromMs, toMs)
                }
            } else {
                try {
                    queryMimo(db, fromMs, toMs)
                } catch (e: Exception) {
                    queryMimoFallback(db, fromMs, toMs)
                }
            }
            val sorted = rows.sortedWith(
                compareByDescending<ModelUsage> { it.totalTokens }.thenByDescending { it.steps }
            )
            // 服务商显示名跟随 AI 模型页（内置 + 自定义服务商的 label），例如 qwen→阿里通义千问、aliyun→阿里云
            val labels = runCatching {
                AiModelManager.allProviders(appCtx).associate { it.id to it.label }
            }.getOrDefault(emptyMap())
            val labeled = sorted.map { m ->
                val lbl = labels[m.provider]?.takeIf { it.isNotBlank() }
                    ?: m.provider.ifBlank { "未知" }
                m.copy(providerLabel = lbl)
            }
            UsageSummary(source, labeled, true)
        } catch (e: Exception) {
            UsageSummary(source, emptyList(), false, "查询 $cliName 用量失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { db.close() }
        }
    }

    private fun queryOpencode(db: SQLiteDatabase, fromMs: Long, toMs: Long): List<ModelUsage> {
        val sql = """
            SELECT COALESCE(json_extract(data,'$DOLLAR.model.providerID'),'') AS provider,
                   COALESCE(json_extract(data,'$DOLLAR.model.id'),'') AS model,
                   COALESCE(json_extract(data,'$DOLLAR.model.variant'),'') AS variant,
                   COUNT(*) AS steps,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.input')),0) AS input,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.output')),0) AS output,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.reasoning')),0) AS reasoning,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.cache.read')),0) AS cache_read,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.cache.write')),0) AS cache_write,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.cost')),0) AS cost
            FROM session_message
            WHERE type='assistant'
              AND data LIKE '%"tokens":%'
              AND time_created >= ? AND time_created < ?
            GROUP BY 1, 2, 3
        """.trimIndent()
        return readGroupedRows(db.rawQuery(sql, arrayOf(fromMs.toString(), toMs.toString())))
    }

    private fun queryMimo(db: SQLiteDatabase, fromMs: Long, toMs: Long): List<ModelUsage> {
        val sql = """
            SELECT COALESCE(json_extract(data,'$DOLLAR.providerID'),'') AS provider,
                   COALESCE(json_extract(data,'$DOLLAR.modelID'),'') AS model,
                   COALESCE(json_extract(data,'$DOLLAR.variant'),'') AS variant,
                   COUNT(*) AS steps,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.input')),0) AS input,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.output')),0) AS output,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.reasoning')),0) AS reasoning,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.cache.read')),0) AS cache_read,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.tokens.cache.write')),0) AS cache_write,
                   COALESCE(SUM(json_extract(data,'$DOLLAR.cost')),0) AS cost
            FROM message
            WHERE data LIKE '%"role":"assistant"%'
              AND data LIKE '%"tokens":%'
              AND time_created >= ? AND time_created < ?
            GROUP BY 1, 2, 3
        """.trimIndent()
        return readGroupedRows(db.rawQuery(sql, arrayOf(fromMs.toString(), toMs.toString())))
    }

    private fun readGroupedRows(c: Cursor): List<ModelUsage> = c.use {
        val out = ArrayList<ModelUsage>()
        while (c.moveToNext()) {
            out.add(
                ModelUsage(
                    provider = c.getString(0).orEmpty(),
                    model = c.getString(1).orEmpty(),
                    variant = c.getString(2).orEmpty(),
                    steps = c.getLong(3).toInt(),
                    inputTokens = c.getLong(4),
                    outputTokens = c.getLong(5),
                    reasoningTokens = c.getLong(6),
                    cacheReadTokens = c.getLong(7),
                    cacheWriteTokens = c.getLong(8),
                    cost = c.getDouble(9),
                )
            )
        }
        out
    }

    /** 旧版 Android SQLite 无 JSON1 时的 opencode 兜底：按 session_v2 的会话汇总（近似按会话更新时间过滤）。 */
    private fun queryOpencodeFallback(db: SQLiteDatabase, fromMs: Long, toMs: Long): List<ModelUsage> {
        val sql = """
            SELECT model, tokens_input, tokens_output, tokens_reasoning,
                   tokens_cache_read, tokens_cache_write, cost
            FROM session_v2
            WHERE time_updated >= ? AND time_updated < ?
        """.trimIndent()
        val acc = LinkedHashMap<String, MutableAccum>()
        db.rawQuery(sql, arrayOf(fromMs.toString(), toMs.toString())).use { c ->
            while (c.moveToNext()) {
                var provider = ""
                var model = ""
                var variant = ""
                runCatching {
                    val o = JSONObject(c.getString(0) ?: "{}")
                    provider = o.optString("providerID", "")
                    model = o.optString("id", "")
                    variant = o.optString("variant", "")
                }
                val key = "$provider\u0000$model\u0000$variant"
                val a = acc.getOrPut(key) { MutableAccum(provider, model, variant) }
                a.input += c.getLong(1)
                a.output += c.getLong(2)
                a.reasoning += c.getLong(3)
                a.cacheRead += c.getLong(4)
                a.cacheWrite += c.getLong(5)
                a.cost += c.getDouble(6)
            }
        }
        return acc.values.map { it.toModelUsage() }
    }

    /** 旧版 Android SQLite 无 JSON1 时的 mimo 兜底：逐行读 data 用 org.json 解析。 */
    private fun queryMimoFallback(db: SQLiteDatabase, fromMs: Long, toMs: Long): List<ModelUsage> {
        val sql = """
            SELECT data FROM message
            WHERE data LIKE '%"role":"assistant"%'
              AND data LIKE '%"tokens":%'
              AND time_created >= ? AND time_created < ?
        """.trimIndent()
        val acc = LinkedHashMap<String, MutableAccum>()
        db.rawQuery(sql, arrayOf(fromMs.toString(), toMs.toString())).use { c ->
            while (c.moveToNext()) {
                val data = c.getString(0) ?: continue
                runCatching {
                    val o = JSONObject(data)
                    if (o.optString("role") != "assistant") return@runCatching
                    val tokens = o.optJSONObject("tokens") ?: return@runCatching
                    val provider = o.optString("providerID", "")
                    val model = o.optString("modelID", "")
                    val variant = o.optString("variant", "")
                    val key = "$provider\u0000$model\u0000$variant"
                    val a = acc.getOrPut(key) { MutableAccum(provider, model, variant) }
                    a.steps++
                    a.input += tokens.optLong("input", 0)
                    a.output += tokens.optLong("output", 0)
                    a.reasoning += tokens.optLong("reasoning", 0)
                    val cache = tokens.optJSONObject("cache")
                    a.cacheRead += cache?.optLong("read", 0) ?: 0
                    a.cacheWrite += cache?.optLong("write", 0) ?: 0
                    a.cost += o.optDouble("cost", 0.0).takeIf { !it.isNaN() } ?: 0.0
                }
            }
        }
        return acc.values.map { it.toModelUsage() }
    }

    private class MutableAccum(val provider: String, val model: String, val variant: String) {
        var steps = 0
        var input = 0L
        var output = 0L
        var reasoning = 0L
        var cacheRead = 0L
        var cacheWrite = 0L
        var cost = 0.0
        fun toModelUsage() = ModelUsage(
            provider, model, variant, steps, input, output, reasoning, cacheRead, cacheWrite, cost,
        )
    }

    // ---------------- 展示格式化（纯函数，便于单测） ----------------

    fun formatNumber(n: Long): String = String.format(Locale.US, "%,d", n)

    fun formatPercent(p: Double): String = String.format(Locale.US, "%.2f%%", p)

    fun formatCost(cost: Double): String = when {
        cost == 0.0 -> "\$0.00"
        kotlin.math.abs(cost) < 0.01 -> String.format(Locale.US, "\$%.4f", cost)
        else -> String.format(Locale.US, "\$%.2f", cost)
    }

    /** UI 展示用：费用为 0 时明确标注「未配置价格」，避免被误认为没有显示/漏算。 */
    fun formatCostWithHint(cost: Double): String =
        if (cost == 0.0) "\$0.00（未配置价格）" else formatCost(cost)
}

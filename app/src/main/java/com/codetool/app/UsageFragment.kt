package com.codetool.app

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.codetool.app.usage.UsageStatsManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.textview.MaterialTextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * 用量查询（工具页子 tab）：按来源（opencode / mimocode）与时间范围统计本地 token、缓存利用率、费用。
 * 只读 CLI 数据库，查询在 IO 线程执行，结果按模型分卡片展示。
 */
class UsageFragment : Fragment() {

    private val sourceLabels = listOf("opencode", "mimocode")
    private val sourceIds = listOf(UsageStatsManager.SOURCE_OPENCODE, UsageStatsManager.SOURCE_MIMO)
    private val rangeLabels = listOf("今天", "最近7天", "最近30天", "全部", "自定义")
    private val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private lateinit var spSource: Spinner
    private lateinit var spRange: Spinner
    private lateinit var layoutCustomDates: View
    private lateinit var btnStart: MaterialButton
    private lateinit var btnEnd: MaterialButton
    private lateinit var btnQuery: MaterialButton
    private lateinit var tvStatus: MaterialTextView
    private lateinit var cardSummary: MaterialCardView
    private lateinit var tvCardSource: MaterialTextView
    private lateinit var tvTotal: MaterialTextView
    private lateinit var tvInput: MaterialTextView
    private lateinit var tvOutput: MaterialTextView
    private lateinit var tvReasoning: MaterialTextView
    private lateinit var tvCacheRead: MaterialTextView
    private lateinit var tvCacheWrite: MaterialTextView
    private lateinit var tvCacheHit: MaterialTextView
    private lateinit var tvCost: MaterialTextView
    private lateinit var tvSteps: MaterialTextView
    private lateinit var tvModelsTitle: MaterialTextView
    private lateinit var modelList: LinearLayout
    private lateinit var tvEmpty: MaterialTextView

    private var startDate: LocalDate = LocalDate.now()
    private var endDate: LocalDate = LocalDate.now()
    private var loadSeq = 0

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val v = inflater.inflate(R.layout.fragment_usage, container, false)
        spSource = v.findViewById(R.id.spUsageSource)
        spRange = v.findViewById(R.id.spUsageRange)
        layoutCustomDates = v.findViewById(R.id.layoutUsageCustomDates)
        btnStart = v.findViewById(R.id.btnUsageStart)
        btnEnd = v.findViewById(R.id.btnUsageEnd)
        btnQuery = v.findViewById(R.id.btnUsageQuery)
        tvStatus = v.findViewById(R.id.tvUsageStatus)
        cardSummary = v.findViewById(R.id.cardUsageSummary)
        tvCardSource = v.findViewById(R.id.tvUsageCardSource)
        tvTotal = v.findViewById(R.id.tvUsageTotal)
        tvInput = v.findViewById(R.id.tvUsageInput)
        tvOutput = v.findViewById(R.id.tvUsageOutput)
        tvReasoning = v.findViewById(R.id.tvUsageReasoning)
        tvCacheRead = v.findViewById(R.id.tvUsageCacheRead)
        tvCacheWrite = v.findViewById(R.id.tvUsageCacheWrite)
        tvCacheHit = v.findViewById(R.id.tvUsageCacheHit)
        tvCost = v.findViewById(R.id.tvUsageCost)
        tvSteps = v.findViewById(R.id.tvUsageSteps)
        tvModelsTitle = v.findViewById(R.id.tvUsageModelsTitle)
        modelList = v.findViewById(R.id.usageModelList)
        tvEmpty = v.findViewById(R.id.tvUsageEmpty)

        val ctx = requireContext()
        spSource.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, sourceLabels)
        spRange.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, rangeLabels)
        (spSource.adapter as? ArrayAdapter<*>)?.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        (spRange.adapter as? ArrayAdapter<*>)?.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spRange.setSelection(1, false) // 默认最近7天

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateCustomDateVisibility()
                if (isResumed) reload()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spSource.onItemSelectedListener = listener
        spRange.onItemSelectedListener = listener

        btnQuery.setOnClickListener { reload() }
        btnStart.setOnClickListener {
            pickDate(startDate) { d ->
                startDate = d
                updateDateButtons()
                if (spRange.selectedItemPosition == 4) reload()
            }
        }
        btnEnd.setOnClickListener {
            pickDate(endDate) { d ->
                endDate = d
                updateDateButtons()
                if (spRange.selectedItemPosition == 4) reload()
            }
        }
        updateDateButtons()
        updateCustomDateVisibility()
        return v
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun updateCustomDateVisibility() {
        if (!::layoutCustomDates.isInitialized) return
        layoutCustomDates.visibility = if (spRange.selectedItemPosition == 4) View.VISIBLE else View.GONE
    }

    private fun updateDateButtons() {
        if (!::btnStart.isInitialized) return
        btnStart.text = "开始 ${startDate.format(dateFmt)}"
        btnEnd.text = "结束 ${endDate.format(dateFmt)}"
    }

    private fun pickDate(current: LocalDate, onPicked: (LocalDate) -> Unit) {
        // MaterialDatePicker 的 selection 是 UTC 零点，需要按 UTC 换回日期
        val seed = current.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val dp = MaterialDatePicker.Builder.datePicker()
            .setSelection(seed)
            .setTitleText("选择日期")
            .build()
        dp.addOnPositiveButtonClickListener { millis ->
            onPicked(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
        }
        dp.show(parentFragmentManager, "usageDatePick")
    }

    /** 返回 (开始毫秒含, 结束毫秒不含, 展示文案)。 */
    private fun boundsFor(idx: Int): Triple<Long, Long, String> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun startMs(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()
        return when (idx) {
            0 -> Triple(startMs(today), Long.MAX_VALUE, "${today.format(dateFmt)}（今天）")
            1 -> {
                val s = today.minusDays(6)
                Triple(startMs(s), Long.MAX_VALUE, "${s.format(dateFmt)} ~ ${today.format(dateFmt)}")
            }
            2 -> {
                val s = today.minusDays(29)
                Triple(startMs(s), Long.MAX_VALUE, "${s.format(dateFmt)} ~ ${today.format(dateFmt)}")
            }
            3 -> Triple(0L, Long.MAX_VALUE, "全部时间")
            else -> {
                val s = if (endDate.isBefore(startDate)) endDate else startDate
                val e = if (endDate.isBefore(startDate)) startDate else endDate
                Triple(startMs(s), startMs(e.plusDays(1)), "${s.format(dateFmt)} ~ ${e.format(dateFmt)}")
            }
        }
    }

    private fun reload() {
        if (!isAdded || !::tvStatus.isInitialized) return
        val idxSrc = spSource.selectedItemPosition.coerceIn(0, sourceIds.lastIndex)
        val idxRange = spRange.selectedItemPosition.coerceIn(0, rangeLabels.lastIndex)
        val (from, to, rangeText) = boundsFor(idxRange)
        val source = sourceIds[idxSrc]
        val seq = ++loadSeq
        tvStatus.text = "查询中…（时间范围大或记录多时需几秒）"
        btnQuery.isEnabled = false
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) {
                UsageStatsManager.query(appCtx, source, from, to)
            }
            if (!isAdded || seq != loadSeq) return@launch
            btnQuery.isEnabled = true
            render(idxSrc, rangeText, summary)
        }
    }

    private fun render(idxSrc: Int, rangeText: String, s: UsageStatsManager.UsageSummary) {
        val sourceLabel = sourceLabels.getOrElse(idxSrc) { sourceIds.getOrElse(idxSrc) { "" } }
        if (!s.available) {
            showEmpty(sourceLabel, rangeText, s.message)
            return
        }
        if (s.models.isEmpty()) {
            showEmpty(sourceLabel, rangeText, "该时间范围内没有用量记录")
            return
        }
        cardSummary.visibility = View.VISIBLE
        tvModelsTitle.visibility = View.VISIBLE
        modelList.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        tvStatus.text = "$sourceLabel · $rangeText · ${s.models.size} 个模型 / " +
            "${UsageStatsManager.formatNumber(s.steps)} 步"

        tvCardSource.text = sourceLabel
        tvTotal.text = UsageStatsManager.formatNumber(s.totalTokens)
        tvInput.text = UsageStatsManager.formatNumber(s.inputTokens)
        tvOutput.text = UsageStatsManager.formatNumber(s.outputTokens)
        tvReasoning.text = UsageStatsManager.formatNumber(s.reasoningTokens)
        tvCacheRead.text = UsageStatsManager.formatNumber(s.cacheReadTokens)
        tvCacheWrite.text = UsageStatsManager.formatNumber(s.cacheWriteTokens)
        tvCacheHit.text = UsageStatsManager.formatPercent(s.cachedInputPercent)
        tvCost.text = UsageStatsManager.formatCostWithHint(s.cost)
        tvSteps.text = UsageStatsManager.formatNumber(s.steps)

        val ctx = requireContext()
        val badgeTextColor = MaterialColors.getColor(
            ctx, com.google.android.material.R.attr.colorOnPrimaryContainer, Color.GRAY
        )
        val badgeBg = ContextCompat.getDrawable(ctx, R.drawable.bg_badge_current)
        modelList.removeAllViews()
        s.models.forEach { m ->
            val row = layoutInflater.inflate(R.layout.item_usage_model, modelList, false)
            val name = row.findViewById<MaterialTextView>(R.id.usageModelName)
            val badge = row.findViewById<MaterialTextView>(R.id.usageModelVariant)
            name.text = when {
                m.model.isNotBlank() -> m.model
                m.provider.isNotBlank() -> m.provider
                else -> "（未知模型）"
            }
            row.findViewById<MaterialTextView>(R.id.usageModelProvider).text =
                m.providerLabel.ifBlank { m.provider.ifBlank { "未知" } }
            if (m.variant.isNotBlank()) {
                badge.text = if (m.variant.startsWith("#")) m.variant else "#${m.variant}"
                badge.background = badgeBg
                badge.setTextColor(badgeTextColor)
                badge.visibility = View.VISIBLE
            } else {
                badge.visibility = View.GONE
            }
            row.findViewById<MaterialTextView>(R.id.usageModelTotal).text =
                UsageStatsManager.formatNumber(m.totalTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelInput).text =
                UsageStatsManager.formatNumber(m.inputTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelOutput).text =
                UsageStatsManager.formatNumber(m.outputTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelReasoning).text =
                UsageStatsManager.formatNumber(m.reasoningTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelCacheRead).text =
                UsageStatsManager.formatNumber(m.cacheReadTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelCacheWrite).text =
                UsageStatsManager.formatNumber(m.cacheWriteTokens)
            row.findViewById<MaterialTextView>(R.id.usageModelCacheHit).text =
                UsageStatsManager.formatPercent(m.cachedInputPercent)
            row.findViewById<MaterialTextView>(R.id.usageModelCost).text =
                UsageStatsManager.formatCostWithHint(m.cost)
            row.findViewById<MaterialTextView>(R.id.usageModelSteps).text =
                UsageStatsManager.formatNumber(m.steps.toLong())
            modelList.addView(row)
        }
    }

    private fun showEmpty(sourceLabel: String, rangeText: String, msg: String) {
        tvStatus.text = "$sourceLabel · $rangeText"
        cardSummary.visibility = View.GONE
        tvModelsTitle.visibility = View.GONE
        modelList.visibility = View.GONE
        tvEmpty.visibility = View.VISIBLE
        tvEmpty.text = msg
    }
}

package com.codetool.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator

/**
 * 工具页：脚本库 / AI 模型 / 用量 / 包管理 / 定时任务 / Skill / MCP / Git / 下载 / 备份，同页 tab 切换。
 * 内嵌 ViewPager2，十个子 tab。首页只做状态展示，管理/破坏性入口都放这里。
 */
class ToolsFragment : Fragment() {

    companion object {
        const val TAB_AI_MODELS = 1
        const val TAB_USAGE = 2
        const val TAB_SCHEDULED = 4
    }

    private var toolbarTitleRef: View? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val v = inflater.inflate(R.layout.fragment_tools, container, false)
        val tabs = v.findViewById<TabLayout>(R.id.toolTabs)
        val pager = v.findViewById<ViewPager2>(R.id.toolPager)
        pager.adapter = InnerAdapter(requireActivity())
        TabLayoutMediator(tabs, pager) { tab, pos ->
            tab.text = when (pos) {
                0 -> "脚本库"
                1 -> "AI 模型"
                2 -> "模型用量"
                3 -> "包管理"
                4 -> "定时任务"
                5 -> "Skill"
                6 -> "MCP"
                7 -> "Git"
                8 -> "下载"
                else -> "备份"
            }
        }.attach()
        return v
    }

    /** 供子页面（如 AI 模型页的定时任务入口）切换到指定 tab。 */
    fun openTab(index: Int) {
        (view?.findViewById<ViewPager2>(R.id.toolPager))?.currentItem = index
    }

    override fun onResume() {
        super.onResume()
        attachToolbarTitleClick()
    }

    override fun onPause() {
        detachToolbarTitleClick()
        super.onPause()
    }

    override fun onDestroyView() {
        detachToolbarTitleClick()
        super.onDestroyView()
    }

    /** 所有工具子页面通用：点击顶部「工具」标题（工具栏或标题文字）返回当前页顶部。 */
    private fun attachToolbarTitleClick() {
        val toolbar = activity?.findViewById<MaterialToolbar>(R.id.toolbar) ?: return
        val listener = View.OnClickListener { scrollCurrentToolPageToTop() }
        toolbar.setOnClickListener(listener)
        toolbarTitleRef = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }
            .firstOrNull { it is TextView }
            ?.also { it.setOnClickListener(listener) }
    }

    private fun detachToolbarTitleClick() {
        val toolbar = activity?.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar?.setOnClickListener(null)
        toolbarTitleRef?.setOnClickListener(null)
        toolbarTitleRef = null
    }

    private fun scrollCurrentToolPageToTop() {
        val pager = view?.findViewById<ViewPager2>(R.id.toolPager) ?: return
        val cls: Class<out Fragment> = when (pager.currentItem) {
            0 -> ScriptsFragment::class.java
            1 -> AiModelsFragment::class.java
            2 -> UsageFragment::class.java
            3 -> PackagesFragment::class.java
            4 -> ScheduledTasksFragment::class.java
            5 -> SkillsFragment::class.java
            6 -> McpFragment::class.java
            7 -> GitFragment::class.java
            8 -> DownloadsFragment::class.java
            else -> RootfsBackupFragment::class.java
        }
        // 子 tab 的 Fragment 由 Activity 的 FragmentManager 承载（FragmentStateAdapter(Activity)）
        val frag = activity?.supportFragmentManager?.fragments?.firstOrNull { cls.isInstance(it) }
            ?: childFragmentManager.fragments.firstOrNull { cls.isInstance(it) }
        val root = frag?.view ?: return
        scrollToTopRecursive(root)
    }

    /** 递归查找当前页面主滚动容器并平滑滚到顶部（支持 ScrollView / NestedScrollView / 竖向 RecyclerView / ListView）。 */
    private fun scrollToTopRecursive(v: View): Boolean {
        when (v) {
            is androidx.core.widget.NestedScrollView -> {
                v.smoothScrollTo(0, 0)
                return true
            }
            is android.widget.ScrollView -> {
                v.smoothScrollTo(0, 0)
                return true
            }
            is RecyclerView -> {
                val lm = v.layoutManager
                if (lm is LinearLayoutManager && lm.orientation == LinearLayoutManager.HORIZONTAL) {
                    return false
                }
                if (v.adapter != null && (v.adapter?.itemCount ?: 0) > 0) {
                    v.smoothScrollToPosition(0)
                }
                return true
            }
            is android.widget.AbsListView -> {
                if (v.adapter != null && v.adapter.count > 0) {
                    v.smoothScrollToPosition(0)
                }
                return true
            }
            is ViewGroup -> {
                for (i in 0 until v.childCount) {
                    if (scrollToTopRecursive(v.getChildAt(i))) return true
                }
            }
        }
        return false
    }

    private class InnerAdapter(fa: FragmentActivity) : FragmentStateAdapter(fa) {
        override fun getItemCount() = 10
        override fun createFragment(position: Int): Fragment = when (position) {
            0 -> ScriptsFragment()
            1 -> AiModelsFragment()
            2 -> UsageFragment()
            3 -> PackagesFragment()
            4 -> ScheduledTasksFragment()
            5 -> SkillsFragment()
            6 -> McpFragment()
            7 -> GitFragment()
            8 -> DownloadsFragment()
            else -> RootfsBackupFragment()
        }
    }
}

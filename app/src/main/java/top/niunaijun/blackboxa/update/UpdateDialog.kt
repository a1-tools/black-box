package top.niunaijun.blackboxa.update

import android.app.Activity
import android.content.res.ColorStateList
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.afollestad.materialdialogs.MaterialDialog
import com.afollestad.materialdialogs.callbacks.onCancel
import com.afollestad.materialdialogs.customview.customView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.update.UpdateManager.State

/**
 * 更新弹窗宿主：把 [UpdateManager] 的 StateFlow 映射到一个自绘内容的 MaterialDialog。
 *
 * 用法：在 Activity 的 onCreate 里调用 [bind]。
 *
 * 标题、正文、进度、按钮都在 `dialog_update.xml` 里，MaterialDialog 只提供圆角窗口。
 * 状态变化（发现新版本 → 下载中 → 下载完成 …）一律原地更新内容，不销毁重建弹窗，
 * 所以切换时不会闪，进度条也能平滑过渡。
 */
object UpdateDialog {

    private var dialog: MaterialDialog? = null
    private var dialogView: View? = null

    /** 弹窗属于哪个 Activity：这里是单例，Activity 重建后不能再去更新旧界面上的弹窗。 */
    private var owner: Activity? = null

    /** 在 Activity onCreate 中调用，绑定状态收集。 */
    fun bind(activity: AppCompatActivity) {
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(o: LifecycleOwner) {
                // 界面销毁（含旋转重建）：关掉它名下的弹窗，别让单例一直攥着已销毁的 Activity
                if (owner === activity) dismiss()
            }
        })
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                UpdateManager.state.collect { render(activity, it) }
            }
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 打开也要渲染：reopen() / 回到前台补提示时状态本身没变，state 流不会再发一次
                UpdateManager.dialogOpen.collect { open ->
                    if (open) render(activity, UpdateManager.state.value) else dismiss()
                }
            }
        }
    }

    private fun render(activity: Activity, state: State) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!UpdateManager.dialogOpen.value || state is State.Idle) {
            dismiss()
            return
        }
        val view = dialogView
        if (dialog?.isShowing == true && view != null && owner === activity) {
            applyState(view, state)
            return
        }
        dismiss()
        show(activity, state)
    }

    private fun show(activity: Activity, state: State) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_update, null)
        // 按钮读点击那一刻的状态：弹窗是原地更新的，创建时的 state 早就过期了
        view.findViewById<View>(R.id.update_positive).setOnClickListener {
            onPositive(activity, UpdateManager.state.value)
        }
        view.findViewById<View>(R.id.update_negative).setOnClickListener {
            onNegative(UpdateManager.state.value)
        }
        view.findViewById<View>(R.id.update_tertiary).setOnClickListener {
            if (UpdateManager.state.value is State.Available) UpdateManager.ignore(activity)
        }
        view.findViewById<TextView>(R.id.update_notes).movementMethod = ScrollingMovementMethod()

        dialogView = view
        owner = activity
        dialog = MaterialDialog(activity).show {
            cornerRadius(20f)
            customView(view = view, scrollable = false, noVerticalPadding = true, horizontalPadding = false)
            noAutoDismiss()
            // 返回键 / 点弹窗外：等同于「稍后」，把管理器的开关也合上，否则下次状态变化又会弹出来
            onCancel { UpdateManager.dismiss() }
        }
        applyState(view, state)
    }

    private fun onPositive(activity: Activity, state: State) {
        when (state) {
            is State.Checking, is State.UpToDate -> UpdateManager.dismiss()
            is State.Available -> UpdateManager.download(activity)
            is State.Downloading -> UpdateManager.dismiss() // 后台下载
            is State.Ready -> UpdateManager.install(activity, state.file)
            is State.NeedPermission -> {
                if (!UpdateManager.openInstallSettings(activity)) {
                    UpdateManager.tip =
                        "这台设备没有直达页面。请到 系统设置 → 应用 → 特殊权限 → 安装未知应用，打开本应用后再点检查更新。"
                    dialogView?.let { applyState(it, state) }
                }
            }
            is State.Failed -> {
                if (state.info != null) UpdateManager.download(activity) else UpdateManager.recheck(activity)
            }
            State.Idle -> Unit
        }
    }

    private fun onNegative(state: State) {
        when (state) {
            is State.Downloading -> UpdateManager.cancelDownload()
            else -> UpdateManager.dismiss() // 稍后 / 关闭 / 取消
        }
    }

    /** 一个状态在弹窗上的全部呈现。null 的部分不显示。 */
    private class Look(
        val icon: Int = R.drawable.ic_update,
        val error: Boolean = false,
        val title: String,
        val subtitle: String? = null,
        val message: String? = null,
        val notes: String? = null,
        /** null 不显示进度区；-1 表示不确定进度；0..100 为百分比 */
        val progress: Int? = null,
        val progressText: String? = null,
        val positive: String? = null,
        val negative: String? = null,
        val tertiary: String? = null,
        val cancelable: Boolean = true
    )

    private fun lookOf(state: State): Look? = when (state) {
        State.Idle -> null
        is State.Checking -> Look(
            title = "检查更新",
            subtitle = "正在获取最新版本…",
            progress = -1,
            negative = "关闭"
        )
        is State.UpToDate -> Look(
            icon = R.drawable.ic_update_done,
            title = "已是最新版本",
            subtitle = "当前版本 ${state.version}",
            positive = "好"
        )
        is State.Available -> {
            val info = state.info
            Look(
                title = "发现新版本 ${info.name}",
                subtitle = versionLine(info),
                notes = formatNotes(info.notes),
                positive = "立即更新",
                // 强制更新：不给「稍后 / 忽略」，也不能点外面关掉
                negative = if (info.force) null else "稍后",
                tertiary = if (info.force) null else "忽略此版本",
                cancelable = !info.force
            )
        }
        is State.Downloading -> {
            val known = state.total > 0
            val pct = if (known) (state.done * 100 / state.total).toInt().coerceIn(0, 100) else -1
            Look(
                title = "正在下载 ${state.info.name}",
                subtitle = "可以收到后台，下载完会通知你",
                progress = pct,
                progressText = if (known) {
                    "${UpdateManager.sizeText(state.done).ifEmpty { "0 MB" }} / ${UpdateManager.sizeText(state.total)}"
                } else {
                    "已下载 ${UpdateManager.sizeText(state.done).ifEmpty { "0 MB" }}"
                },
                positive = "后台下载",
                negative = "取消下载",
                cancelable = false
            )
        }
        is State.Ready -> Look(
            icon = R.drawable.ic_update_done,
            title = "${state.info.name} 已下载好",
            subtitle = "安装后即可完成更新",
            notes = formatNotes(state.info.notes),
            positive = "立即安装",
            negative = "稍后"
        )
        is State.NeedPermission -> Look(
            title = "需要允许安装",
            subtitle = "${state.info.name} 已下载好",
            message = "系统要求先允许本应用安装应用（只需允许这一次），返回后会自动继续安装。",
            positive = "去允许",
            negative = "取消"
        )
        is State.Failed -> Look(
            icon = R.drawable.ic_update_error,
            error = true,
            title = if (state.info == null) "检查更新失败" else "下载中断",
            subtitle = state.info?.let { "新版本 ${it.name}" },
            message = state.message +
                (if (state.kept > 0) "\n已下载 ${UpdateManager.sizeText(state.kept)}，重试会接着下。" else ""),
            positive = "重试",
            negative = "关闭"
        )
    }

    private fun versionLine(info: AppUpdate.Info): String {
        val size = UpdateManager.sizeText(info.size)
        return "当前 ${UpdateManager.currentVersion}" + if (size.isEmpty()) "" else " · 安装包 $size"
    }

    /** 更新说明按分号 / 换行拆成条目；只有一句时原样显示。 */
    internal fun formatNotes(notes: String): String {
        val parts = notes.split('\n', '；', ';').map { it.trim().trimEnd('。', '.') }.filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "修复已知问题，优化使用体验"
            parts.size == 1 -> parts[0]
            else -> parts.joinToString("\n") { "•  $it" }
        }
    }

    /** 原地把 [state] 画到弹窗上。 */
    private fun applyState(view: View, state: State) {
        val look = lookOf(state) ?: return
        val context = view.context

        view.findViewById<ImageView>(R.id.update_icon).setImageResource(look.icon)
        view.findViewById<View>(R.id.update_icon_box).backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, if (look.error) R.color.update_error else R.color.primary)
        )
        view.findViewById<TextView>(R.id.update_title).text = look.title
        setTextOrGone(view.findViewById(R.id.update_subtitle), look.subtitle)
        setTextOrGone(view.findViewById(R.id.update_message), look.message)

        view.findViewById<View>(R.id.update_notes_box).visibility = if (look.notes != null) View.VISIBLE else View.GONE
        look.notes?.let { view.findViewById<TextView>(R.id.update_notes).text = it }

        val progressBox = view.findViewById<View>(R.id.update_progress_box)
        val bar = view.findViewById<LinearProgressIndicator>(R.id.update_progress)
        val spinner = view.findViewById<LinearProgressIndicator>(R.id.update_progress_indeterminate)
        val labels = view.findViewById<View>(R.id.update_progress_labels)
        val p = look.progress
        if (p == null) {
            progressBox.visibility = View.GONE
        } else {
            progressBox.visibility = View.VISIBLE
            val known = p >= 0
            bar.visibility = if (known) View.VISIBLE else View.GONE
            spinner.visibility = if (known) View.GONE else View.VISIBLE
            if (known) bar.setProgressCompat(p, true)
            // 检查更新时没有数字可显示，整行收起；下载但总大小未知时只留右侧的「已下载」
            labels.visibility = if (known || look.progressText != null) View.VISIBLE else View.GONE
            view.findViewById<TextView>(R.id.update_progress_pct).text = if (known) "$p%" else ""
            view.findViewById<TextView>(R.id.update_progress_text).text = look.progressText.orEmpty()
        }

        val tip = UpdateManager.tip?.takeIf { it.isNotBlank() && state is State.NeedPermission }
        setTextOrGone(view.findViewById(R.id.update_tip), tip)

        setTextOrGone(view.findViewById<MaterialButton>(R.id.update_positive), look.positive)
        setTextOrGone(view.findViewById<MaterialButton>(R.id.update_negative), look.negative)
        setTextOrGone(view.findViewById<MaterialButton>(R.id.update_tertiary), look.tertiary)
        val hasSecondary = look.negative != null || look.tertiary != null
        view.findViewById<View>(R.id.update_secondary_row).visibility = if (hasSecondary) View.VISIBLE else View.GONE
        // 文字按钮自带上下留白；只剩主按钮时把底部留白补回 24dp，四边才一致
        val bottom = ((if (hasSecondary) 12 else 24) * context.resources.displayMetrics.density).toInt()
        view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)

        dialog?.cancelable(look.cancelable)
        dialog?.cancelOnTouchOutside(look.cancelable)
    }

    private fun setTextOrGone(view: TextView, text: String?) {
        if (text == null) {
            view.visibility = View.GONE
        } else {
            view.text = text
            view.visibility = View.VISIBLE
        }
    }

    private fun dismiss() {
        runCatching { dialog?.dismiss() }
        dialog = null
        dialogView = null
        owner = null
    }
}

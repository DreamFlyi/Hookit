package com.dreamfly.hookit.runtime

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import android.widget.TextView
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.HookRecovery
import com.dreamfly.hookit.core.PresetRuntimeTargets
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QQ Music cleanup scoped to verified resource names/types and host update APIs.
 * Promotions are filtered before RecyclerView creates holders; ordinary layout containers are
 * removed on the next main-loop turn, outside attachment and binding traversal.
 */
internal class MusicMyPageCleanup(private val config: AppProfile, private val loader: ClassLoader,
    private val failed: () -> Unit) {
    private fun enabled(id: String) = config.rules.firstOrNull { it.id == id && it.presetId == id }?.enabled
        ?: (id in PresetRuntimeTargets.musicMyPageSplit && member)

    private val member = config.rules.any {
        it.id == PresetRuntimeTargets.MUSIC_MY_PAGE && it.presetId == it.id && it.enabled && it.descriptor != null
    }
    private val checkIn = enabled(PresetRuntimeTargets.MUSIC_MY_CHECK_IN)
    private val dress = enabled(PresetRuntimeTargets.MUSIC_MY_DRESS)
    private val gold = enabled(PresetRuntimeTargets.MUSIC_PROFILE_GOLD)
    private val suggest = enabled(PresetRuntimeTargets.MUSIC_SEARCH_SUGGEST)
    private val rows = enabled(PresetRuntimeTargets.MUSIC_MORE_ROWS)
    private val compact = enabled(PresetRuntimeTargets.MUSIC_MORE_COMPACT)
    private val favorAd = enabled(PresetRuntimeTargets.MUSIC_FAVOR_AD)
    private val profileAd = enabled(PresetRuntimeTargets.MUSIC_PROFILE_AD)
    private val active = AtomicBoolean(config.packageName == PACKAGE &&
        (member || checkIn || dress || gold || suggest || rows || compact || favorAd || profileAd))

    private val resources = WeakHashMap<Resources, Ids>()
    private val hidden = WeakHashMap<View, Unit>()
    private data class MyPageMask(val mode: MusicVisibilityPolicy.Mode, var hostVisibility: Int)
    private val myPageMasks = WeakHashMap<View, MyPageMask>()
    private val mutating = ThreadLocal<Boolean>()
    private val mainDelegate = lazy { Handler(Looper.getMainLooper()) }
    private val main by mainDelegate
    private val pending = WeakHashMap<View, Unit>()
    private val recycledRows = WeakHashMap<View, RowLayout>()

    /** 宿主行绑定的标题读取器；类被改名时为空，退回文字匹配。 */
    private val rowTitle by lazy { runCatching { settingClass()?.getMethod("getTitleText") }.getOrNull() }
    private val rowType by lazy { runCatching { settingClass()?.getMethod("getType") }.getOrNull() }
    private val findFragment by lazy {
        runCatching { Class.forName("androidx.fragment.app.FragmentManager", false, loader)
            .getMethod("findFragment", View::class.java) }.getOrNull()
    }

    fun disable() {
        active.set(false)
        // Preference callbacks and rule reconciliation run outside the UI thread. Restoring a
        // bound row here can throw CalledFromWrongThreadException into the host callback.
        // Recycled rows are only collapsed inside defer(), after this Handler is initialized.
        // Take the snapshot on its queue: a callback already past its active check may still add
        // a row after disable() runs. Queued callbacks that have not started observe active=false.
        if (mainDelegate.isInitialized()) main.post {
            synchronized(recycledRows) { recycledRows.keys.toList() }
                .forEach { row -> mutate { restoreRecycledRow(row) } }
            val masks = synchronized(myPageMasks) { myPageMasks.toMap().also { myPageMasks.clear() } }
            masks.forEach { (view, mask) ->
                // If the host already set a different value after disabling, leave it alone.
                if (view.visibility == MusicVisibilityPolicy.apply(mask.mode, mask.hostVisibility))
                    mutate { view.visibility = mask.hostVisibility }
            }
        }
        synchronized(hidden) { hidden.clear() }
        synchronized(resources) { resources.clear() }
    }

    fun installHelpers(backend: HookBackend): List<HookLease> {
        if (!active.get()) return emptyList()
        val leases = mutableListOf<HookLease>()
        fun install(block: () -> HookLease) {
            try { leases += block() }
            catch (_: Exception) { failed() }
            catch (_: LinkageError) { failed() }
        }
        // 「我的页面」规则自带 onAttachedToWindow；其它视图开关单独打开时需要自己装一个。
        if (!member) {
            install {
                backend.installContext(View::class.java.getDeclaredMethod("onAttachedToWindow")) { receiver, _, original ->
                    HookRecovery.invoke(original, failed) { proceed ->
                        proceed().also { (receiver as? View)?.let(::onAttached) }
                    }
                }
            }
        }
        install {
            val visibility = View::class.java.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType)
            backend.installContext(visibility) { receiver, args, original ->
                if (active.get() && receiver is View && mutating.get() != true) {
                    val requested = args[0] as Int
                    val masked = synchronized(myPageMasks) {
                        myPageMasks[receiver]?.let { mask ->
                            mask.hostVisibility = requested
                            MusicVisibilityPolicy.apply(mask.mode, requested)
                        }
                    }
                    if (masked != null) args[0] = masked
                    else if (synchronized(hidden) { hidden.containsKey(receiver) }) args[0] = View.GONE
                }
                original()
            }
        }
        if (suggest) leases += searchBinding(backend)
        if (rows) {
            leases += promotionAdapters(backend)
            leases += rowBinding(backend)
        }
        leases += dynamicViews(backend)
        return leases
    }

    private fun dynamicViews(backend: HookBackend): List<HookLease> = runCatching {
        val target = ViewGroup::class.java.getDeclaredMethod("addView", View::class.java,
            Int::class.javaPrimitiveType, ViewGroup.LayoutParams::class.java)
        listOf(backend.installContext(target) { _, args, original ->
            HookRecovery.invoke(original, failed) { proceed ->
                proceed().also { (args.firstOrNull() as? View)?.let(::onAdded) }
            }
        })
    }.getOrElse {
        failed()
        emptyList()
    }

    private fun onAdded(view: View, depth: Int = 0) {
        if (!active.get() || mutating.get() == true || depth > 8) return
        onAttached(view)
        (view as? ViewGroup)?.let { group ->
            for (index in 0 until group.childCount) onAdded(group.getChildAt(index), depth + 1)
        }
    }

    /**
     * 推荐词的两条写入路径都要改写：`setHint` 只是转调私有 `h`，而滚动、换页与动画重排会直接
     * 再调一次 `h`。只拦 `setHint` 时，宿主后续刷新会把推荐词又写回去——这正是"去除失败"。
     * 这里只改参数，不再遍历视图树收 TextView：那种做法会把宿主回收复用的视图永久压成 0。
     */
    private fun searchBinding(backend: HookBackend): List<HookLease> = runCatching {
        val type = Class.forName(SEARCH_CLASS, false, loader)
        val targets = listOfNotNull(
            runCatching {
                type.getDeclaredMethod("setHint", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
            }.getOrNull(),
            runCatching {
                type.getDeclaredMethod("h", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
            }.getOrNull(),
        )
        if (targets.isEmpty()) {
            failed()
            return@runCatching emptyList<HookLease>()
        }
        // A later registration failure must not discard earlier handles: those hooks would
        // otherwise stay installed after disabling/reloading the profile.
        targets.mapNotNull { target ->
            try {
                backend.installContext(target) { _, args, original ->
                    if (!active.get()) return@installContext original()
                    // 宿主对空串会回退到它自己的默认文案，所以给一个中性的"搜索"。
                    args[0] = "搜索"; args[1] = ""; args[2] = false
                    original()
                }
            } catch (_: Exception) { failed(); null }
            catch (_: LinkageError) { failed(); null }
        }
    }.getOrElse {
        failed()
        emptyList()
    }

    /** Remove entries before RecyclerView creates their rows, keeping its position/count contract. */
    private fun promotionAdapters(backend: HookBackend): List<HookLease> {
        val setting = settingClass() ?: return emptyList()
        return listOf("c3", "x0", "mode.c3", "mode.m2", "mode.q", "mode.v0").mapNotNull { name -> runCatching {
            val type = Class.forName("com.tencent.qqmusic.fragment.morefeatures.$name", false, loader)
            val field = type.declaredFields.single { List::class.java.isAssignableFrom(it.type) }
                .apply { isAccessible = true }
            backend.installContext(type.getDeclaredMethod("getItemCount")) { receiver, _, original ->
                if (!active.get()) return@installContext original()
                HookRecovery.invoke(original, failed) { proceed ->
                    val entries = field.get(receiver) as? List<*>
                    if (entries != null) {
                        val filtered = MusicPromotionEntries.filter(entries, { entry ->
                            if (setting.isInstance(entry)) rowTitle?.invoke(entry)?.toString() else null
                        }, { entry ->
                            if (setting.isInstance(entry)) rowType?.invoke(entry) as? Int else null
                        })
                        if (filtered.size != entries.size) field.set(receiver, ArrayList(filtered))
                    }
                    proceed()
                }
            }
        }.getOrNull() }
    }

    private fun rowBinding(backend: HookBackend): List<HookLease> = runCatching {
        val setting = settingClass() ?: return@runCatching emptyList()
        val target = Class.forName(VIEW_CLASS, false, loader).getDeclaredMethod("setSetting", setting)
        listOf(backend.installContext(target) { receiver, args, original ->
            if (!active.get() || receiver !is View) return@installContext original()
            HookRecovery.invoke(original, failed) { proceed ->
                val title = rowTitle?.invoke(args.firstOrNull())?.toString()
                val ids = ids(receiver)
                if (!MusicPromotionEntries.matches(title)) restorePromotionRow(receiver, ids)
                proceed().also {
                    if (MusicPromotionEntries.matches(title)) defer(receiver) {
                        removePromotion(receiver, ids)
                    }
                }
            }
        })
    }.getOrElse { emptyList() }

    fun onAttached(view: View) {
        if (!active.get() || mutating.get() == true) return
        if (view.context.packageName != PACKAGE) return
        val ids = ids(view)
        val moreList = compact && isMoreList(view, ids)
        val moreMessage = compact && (hasType(view, MESSAGE_ROW) || (view.matches(ids.messageRow) &&
            view is android.widget.RelativeLayout))
        val topEntrance = compact && (hasType(view, TOP_ENTRANCE) ||
            view.matches(ids.topCard) && hasType(view, ROUNDED_LAYOUT))
        val advertise = favorAd && hasType(view, FAVOR_AD)
        // TMENativeAdContainer 是宿主通用的原生广告容器：我的页面、首页推荐流（recmiddlead）
        // 与雷达页都在用。只有落在我页子树里的那个才收，否则整块推荐流会被一起收掉——这正是
        // 「开启个人页原生广告后首页空白」的原因。
        val personalAd = profileAd && personalAd(view, ids)
        val myPageTarget = myPageTarget(view, ids)
        val promotionText = rows && view is TextView
        if (!moreList && !moreMessage && !topEntrance && !advertise && !personalAd &&
            myPageTarget == null && !promotionText) return
        mutate {
            when {
                advertise -> detach(view)
                myPageTarget != null -> maskMyPage(myPageTarget.first, myPageTarget.second)
                personalAd -> maskMyPage(view, MusicVisibilityPolicy.Mode.COLLAPSE_SLOT)
                topEntrance -> collapseWithEmptyParents(view)
                moreList -> relaxList(view)
                moreMessage -> compactBlock(view)
                promotionText -> hidePromotion(view, ids)
            }
        }
    }

    private fun ancestors(view: View) = generateSequence(view.parent as? View) { it.parent as? View }.take(12)

    private fun personalAd(view: View, ids: Ids): Boolean {
        // Child images belong to the ad slot; a shared image class is not sufficient evidence.
        if (!hasType(view, PROFILE_AD)) return false
        val parents = ancestors(view).toList()
        if (MusicProfileAdScope.accepts(view.id, ids.profileAd, parents.map(View::getId), ids.profile)) return true
        if (parents.any { isAccountHeader(it, ids) }) return true
        return runCatching { findFragment?.invoke(null, view)?.javaClass?.name == MY_MUSIC_FRAGMENT }.getOrDefault(false)
    }

    private fun myPageTarget(view: View, ids: Ids): Pair<View, MusicVisibilityPolicy.Mode>? {
        val parent = view.parent as? ViewGroup ?: return null
        if ((checkIn || dress) && isContainer(parent) && hasType(view, ASYNC_IMAGE)) {
            val explicit = view.matches(ids.checkIn) || view.matches(ids.dress)
            val toolbar = parent.matches(ids.toolbar) || ids.legacyToolbar && explicit ||
                hasDirectChild(parent) { hasType(it, MESSAGE_CENTER) } &&
                ancestors(parent).any { hasType(it, DESKTOP_HEADER) }
            if (toolbar && MusicVisibilityPolicy.toolbarSelected(view.id, ids.checkIn, ids.dress,
                    view.contentDescription?.toString()?.trim(), checkIn, dress))
                return view to MusicVisibilityPolicy.Mode.KEEP_SLOT
        }
        if (checkIn && view is TextView && view.matches(ids.checkInHint) && parent.matches(ids.toolbar))
            return view to MusicVisibilityPolicy.Mode.KEEP_SLOT
        if (!member && !gold) return null

        // Only collapse a verified card or the isolated wrapper of a verified legacy image.
        // Matching a title or walking to an empty parent can swallow the asynchronously bound
        // profile header, whose username/avatar may not be present yet.
        val candidate = when {
            isContainer(view) && (member && view.matches(ids.memberCard) || gold && view.matches(ids.goldCard)) -> view
            view is ImageView && (member && view.matches(ids.memberImage) || gold && view.matches(ids.goldImage)) -> {
                if (parent.matches(ids.memberCard) || parent.matches(ids.goldCard) ||
                    ids.legacyImageWrapper && hasType(parent, ROUNDED_LAYOUT) && parent.parent is View &&
                    (parent.parent as View).id in ids.profile && !hasDirectChild(parent) {
                        // A shared container for both promotional roles is not a card.
                        it !== view && (it.matches(ids.memberImage) || it.matches(ids.goldImage))
                    }) parent else return null
            }
            else -> return null
        }
        if (isAccountHeader(candidate, ids) || candidate !is ViewGroup || holdsList(candidate, 0) ||
            !ancestors(candidate).any { isAccountHeader(it, ids) }) return null
        return candidate to MusicVisibilityPolicy.Mode.COLLAPSE_SLOT
    }

    private fun maskMyPage(view: View, mode: MusicVisibilityPolicy.Mode) {
        if (view is ViewGroup && holdsList(view, 0)) return
        // Prepare the main queue before publishing the mask: a later host visibility request can
        // be transformed even if there was no initial change.
        main
        val visibility = synchronized(myPageMasks) {
            myPageMasks.getOrPut(view) { MyPageMask(mode, view.visibility) }.hostVisibility
        }
        val target = MusicVisibilityPolicy.apply(mode, visibility)
        if (view.visibility != target) view.visibility = target
    }

    private fun isAccountHeader(view: View, ids: Ids): Boolean = isContainer(view) &&
        (view.id in ids.profile || hasDirectChild(view as ViewGroup) { child ->
            child.matches(ids.accountName) || child is ViewGroup &&
                hasDirectChild(child) { it.matches(ids.accountName) }
        })

    private inline fun hasDirectChild(group: ViewGroup, predicate: (View) -> Boolean) =
        (0 until group.childCount).any { predicate(group.getChildAt(it)) }

    // ---- 搜索框推荐词由 searchBinding(@SearchInputAnimationView.setHint / .h) 处理 ----

    // ---- 更多页布局 ----

    private fun isMoreList(view: View, ids: Ids): Boolean {
        if (!hasType(view, RECYCLER)) return false
        if (view.matches(ids.moreList)) return true
        if (moreListContainer(view) == null) return false
        val manager = runCatching { view.javaClass.getMethod("getLayoutManager").invoke(view) }.getOrNull()
        return manager?.javaClass?.name == MORE_LAYOUT_MANAGER
    }

    private fun moreListContainer(view: View): ViewGroup? = (view.parent as? ViewGroup)?.takeIf {
        it.childCount == 1 && it.getChildAt(0) === view && hasType(it, ROUNDED_LAYOUT)
    }

    /** 收紧列表及只承载该列表的卡片。条目高度由内容决定。 */
    private fun relaxList(view: View) {
        clearVerticalPadding(view)
        moreListContainer(view)?.let(::clearVerticalPadding)
        view.overScrollMode = View.OVER_SCROLL_NEVER
        val params = view.layoutParams
        if (params != null && params.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            view.layoutParams = params
        }
    }

    private fun clearVerticalPadding(view: View) {
        if (view.paddingTop == 0 && view.paddingBottom == 0) return
        if (view.isPaddingRelative) view.setPaddingRelative(view.paddingStart, 0, view.paddingEnd, 0)
        else view.setPadding(view.paddingLeft, 0, view.paddingRight, 0)
    }

    /** 去掉消息行的上下留白，由内容决定高度。 */
    private fun compactBlock(view: View) {
        clearVerticalPadding(view)
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val changed = params.topMargin != 0 || params.bottomMargin != 0 ||
            params.height != ViewGroup.LayoutParams.WRAP_CONTENT
        if (!changed) return
        params.topMargin = 0
        params.bottomMargin = 0
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT
        view.layoutParams = params
        view.requestLayout()
    }

    /** Text fallback is confined to the known more-page list. */
    private fun hidePromotion(view: TextView, ids: Ids) {
        val text = view.text?.toString() ?: return
        if (!MusicPromotionEntries.matches(text) || rowContainer(view, ids) == null) return
        defer(view) { removePromotion(view, ids) }
    }

    private fun rowContainer(view: View, ids: Ids): View? {
        var child: View = view
        var parent = view.parent as? View
        var depth = 0
        while (parent != null && depth++ < 10) {
            if (isMoreList(parent, ids)) return child
            child = parent
            parent = parent.parent as? View
        }
        return null
    }

    private fun removePromotion(view: View, ids: Ids) {
        val row = rowContainer(view, ids)
            ?: generateSequence(view as View?) { it.parent as? View }.take(10)
                .firstOrNull { hasType(it, VIEW_CLASS) } ?: return
        val parent = row.parent as? ViewGroup ?: return
        if (hasType(parent, RECYCLER)) collapseRecycledRow(row) else detach(row)
    }

    private fun collapseRecycledRow(row: View) {
        val params = row.layoutParams
        if (params != null) synchronized(recycledRows) {
            recycledRows.getOrPut(row) {
                val margins = params as? ViewGroup.MarginLayoutParams
                RowLayout(row.visibility, params.width, params.height,
                    margins?.leftMargin ?: 0, margins?.topMargin ?: 0, margins?.rightMargin ?: 0, margins?.bottomMargin ?: 0)
            }
        }
        collapse(row)
    }

    private fun restorePromotionRow(view: View, ids: Ids) {
        rowContainer(view, ids)?.let(::restoreRecycledRow)
    }

    private fun restoreRecycledRow(row: View) {
        val state = synchronized(recycledRows) { recycledRows.remove(row) } ?: return
        synchronized(hidden) { hidden.remove(row) }
        val params = row.layoutParams
        if (params != null) {
            params.width = state.width
            params.height = state.height
            if (params is ViewGroup.MarginLayoutParams) params.setMargins(
                state.left, state.top, state.right, state.bottom)
            row.layoutParams = params
        }
        row.visibility = state.visibility
        row.requestLayout()
    }

    private fun collapseWithEmptyParents(view: View) {
        collapse(view)
        var parent = view.parent as? ViewGroup
        var depth = 0
        while (parent != null && depth++ < 4 &&
            !hasType(parent, RECYCLER)) {
            if (hasVisibleContent(parent)) break
            collapse(parent)
            parent = parent.parent as? ViewGroup
        }
    }

    /** Never change the child array while Android is dispatching attachment or RecyclerView binds. */
    private fun detach(view: View) {
        collapse(view)
        defer(view) { (view.parent as? ViewGroup)?.removeView(view) }
    }

    private fun defer(view: View, block: () -> Unit) {
        synchronized(pending) { if (pending.put(view, Unit) != null) return }
        main.post {
            synchronized(pending) { pending.remove(view) }
            if (active.get()) mutate(block)
        }
    }

    // ---- 通用 ----

    private fun mutate(block: () -> Unit) {
        mutating.set(true)
        try { block() }
        catch (_: Exception) { active.set(false); failed() }
        catch (_: LinkageError) { active.set(false); failed() }
        finally { mutating.remove() }
    }

    @Suppress("DEPRECATION")
    private fun ids(view: View): Ids = synchronized(resources) {
        val res = view.resources
        resources.getOrPut(res) {
            fun id(name: String) = res.getIdentifier(name, "id", PACKAGE).takeIf { it > 0 } ?: View.NO_ID
            fun profileIds(vararg names: String) = names.map(::id).filter { it > 0 }.toSet()
            val version = runCatching { view.context.packageManager.getPackageInfo(PACKAGE, 0).longVersionCode }
                .getOrDefault(0L)
            // Short resource names can be reused for unrelated views in later builds.
            // Only try a layout alias in a release where its role was checked.
            val accountName = id("my_music_username")
            when (version) {
                7408L, 7458L -> Ids(dress = id("hdw"), checkIn = id("hg9"), legacyToolbar = true,
                    memberImage = id("n6v"), goldImage = id("n5j"), memberCard = id("n58e"), goldCard = id("n55d"),
                    profile = profileIds("n57"), accountName = accountName)
                7508L -> Ids(dress = id("hfy"), checkIn = id("hia"), legacyToolbar = true,
                    memberImage = id("n8u"), goldImage = id("n7i"), memberCard = id("n8u"), goldCard = id("n7i"),
                    legacyImageWrapper = true, profile = profileIds("n76"), accountName = accountName,
                    moreList = id("j1q"), messageRow = id("bai"), topCard = id("n79"), profileAd = id("bay"))
                7708L -> Ids(dress = id("hlf"), checkIn = id("hnt"), checkInHint = id("hnu"), toolbar = id("h5g"),
                    memberCard = id("nn2"), goldCard = id("nmw"), profile = profileIds("nl_", "nla"),
                    accountName = accountName, moreList = id("j82"))
                // The static two-card layout is separate from the server-driven Rt entrances.
                7808L -> Ids(memberCard = id("nox"), goldCard = id("nng"),
                    profile = profileIds("nn5"), accountName = accountName)
                else -> Ids(accountName = accountName)
            }
        }
    }

    private fun collapse(view: View) {
        // 任何包着 RecyclerView 的容器都不能收：那是列表本体（首页推荐流也在其中），
        // 一旦被收成 0x0，整块内容就是空白，而不是少一张卡片。
        if (view is ViewGroup && holdsList(view, 0)) return
        synchronized(hidden) { hidden[view] = Unit }
        if (view.visibility != View.GONE) view.visibility = View.GONE
        view.minimumWidth = 0
        view.minimumHeight = 0
        val params = view.layoutParams ?: return
        var changed = params.width != 0 || params.height != 0
        params.width = 0
        params.height = 0
        if (params is ViewGroup.MarginLayoutParams) {
            changed = changed || params.leftMargin != 0 || params.topMargin != 0 || params.rightMargin != 0 ||
                params.bottomMargin != 0 || params.marginStart != 0 || params.marginEnd != 0
            params.setMargins(0, 0, 0, 0)
            params.marginStart = 0
            params.marginEnd = 0
        }
        // ConstraintLayout resolves weighted sibling chains with the gone margins of the removed view.
        runCatching {
            val type = params.javaClass
            listOf("goneLeftMargin", "goneTopMargin", "goneRightMargin", "goneBottomMargin").forEach { name ->
                val field = type.getField(name).apply { isAccessible = true }
                if (field.getInt(params) != 0) changed = true
                field.setInt(params, 0)
            }
        }
        if (changed) view.layoutParams = params
    }

    /** 有界递归：容器里只要还有 RecyclerView 就说明它是列表外壳，不是要精简的单张卡片。 */
    private fun holdsList(group: ViewGroup, depth: Int): Boolean {
        if (depth > 4) return false
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index) ?: continue
            if (hasType(child, RECYCLER)) return true
            if (child is ViewGroup && holdsList(child, depth + 1)) return true
        }
        return false
    }

    private fun hasVisibleContent(group: ViewGroup): Boolean = (0 until group.childCount).any { index ->
        MusicViewContent.hasContent(group.getChildAt(index),
            visible = { it.visibility == View.VISIBLE },
            placeholder = { it is android.widget.Space || hasType(it, "androidx.constraintlayout.widget.Guideline") ||
                hasType(it, "androidx.constraintlayout.widget.ConstraintHelper") },
            children = { node -> (node as? ViewGroup)?.let { parent ->
                (0 until parent.childCount).map(parent::getChildAt)
            } })
    }

    private fun settingClass(): Class<*>? = runCatching { Class.forName(SETTING_CLASS, false, loader) }.getOrNull()

    private fun isContainer(view: View) = view is ViewGroup && hasType(view, "androidx.constraintlayout.widget.ConstraintLayout")
    private fun hasType(view: View, name: String) = generateSequence(view.javaClass as Class<*>?) { it.superclass }.any { it.name == name }
    private fun View.matches(target: Int) = target > 0 && id == target

    private data class RowLayout(val visibility: Int, val width: Int, val height: Int,
        val left: Int, val top: Int, val right: Int, val bottom: Int)

    private data class Ids(
        val dress: Int = View.NO_ID,
        val checkIn: Int = View.NO_ID,
        val checkInHint: Int = View.NO_ID,
        val toolbar: Int = View.NO_ID,
        val legacyToolbar: Boolean = false,
        val legacyImageWrapper: Boolean = false,
        val memberImage: Int = View.NO_ID,
        val goldImage: Int = View.NO_ID,
        val memberCard: Int = View.NO_ID,
        val goldCard: Int = View.NO_ID,
        val profile: Set<Int> = emptySet(),
        val accountName: Int = View.NO_ID,
        val moreList: Int = View.NO_ID,
        val messageRow: Int = View.NO_ID,
        val topCard: Int = View.NO_ID,
        val profileAd: Int = View.NO_ID,
    )

    private companion object {
        const val PACKAGE = "com.tencent.qqmusic"
        const val VIEW_CLASS = "com.tencent.qqmusic.fragment.morefeatures.settings.view.SettingView"
        const val SETTING_CLASS = "com.tencent.qqmusic.fragment.morefeatures.settings.base.Setting"

        const val SEARCH_CLASS = "com.tencent.qqmusic.ui.SearchInputAnimationView"
        const val TOP_ENTRANCE = "com.tencent.qqmusic.fragment.morefeatures.ui.TopEntranceView"
        const val PROFILE_AD = "com.tencentmusic.ad.integration.nativead.TMENativeAdContainer"
        const val ASYNC_IMAGE = "com.tencent.component.widget.AsyncImageView"
        const val RECYCLER = "androidx.recyclerview.widget.RecyclerView"
        const val MORE_LAYOUT_MANAGER = "com.tencent.qqmusic.fragment.morefeatures.ui.SafeLinearLayoutManager"
        const val MESSAGE_ROW = "com.tencent.qqmusic.fragment.morefeatures.settings.view.MsgEntryView"
        const val MESSAGE_CENTER = "com.tencent.qqmusic.ui.im.MessageCenterView"
        const val DESKTOP_HEADER = "com.tencent.qqmusic.ui.customview.TranslationListenableConstraintLayout"
        const val ROUNDED_LAYOUT = "com.tencent.qqmusic.ui.RoundedConstraintLayout"
        const val MY_MUSIC_FRAGMENT = "com.tencent.qqmusic.fragment.mymusic.recommend.MyMusicRecommendFragment"

        /** 收藏页顶部推广条：整块 LinearLayout，命中就 removeView。 */
        const val FAVOR_AD = "com.tencent.qqmusic.business.ad.topbarad.apkdownload.MyFavorTopAdCommonItem"

    }
}

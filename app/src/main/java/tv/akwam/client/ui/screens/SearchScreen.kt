package tv.akwam.client.ui.screens

import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import tv.akwam.client.data.Card
import tv.akwam.client.data.Playback
import tv.akwam.client.ui.CardGrid
import tv.akwam.client.ui.Focus
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.StateView
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.Ui

/**
 * Search (`/?s=<query>`). The site has no autocomplete, so results are fetched
 * on submit (remote keyboard "بحث" key or the button).
 */
class SearchScreen(host: Host) : Screen(host) {

    private lateinit var field: EditText
    private lateinit var resultsColumn: LinearLayout
    private lateinit var state: StateView
    private lateinit var recentHolder: LinearLayout

    private var activeQuery: String = ""
    private var currentPage: Int = 0
    private var hasNext: Boolean = false
    private var loading: Boolean = false
    private var resultCount: Int = 0
    private var moreRow: LinearLayout? = null

    override fun build(): View {
        val root = FrameLayout(ctx).apply { setBackgroundColor(Theme.BG) }
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, Theme.dp(ctx, 96), 0, 0)
        }
        root.addView(
            outer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        outer.addView(
            pageHeader("البحث", "ابحث عن فيلم أو مسلسل أو حلقة على أكوام"),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 4),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 12)
            )
        }

        field = EditText(ctx).apply {
            hint = "اسم الفيلم أو المسلسل…"
            setSingleLine(true)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Theme.TEXT)
            setHintTextColor(Theme.TEXT_FAINT)
            typeface = Theme.regular
            background = Theme.outline(Theme.SURFACE_2, 12f, 1f, Theme.STROKE, ctx)
            setPadding(
                Theme.dp(ctx, 20), Theme.dp(ctx, 12),
                Theme.dp(ctx, 20), Theme.dp(ctx, 12)
            )
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isFocusable = true
            isFocusableInTouchMode = true
            setText(prefs.lastSearch)
            setSelection(text.length)
            setOnFocusChangeListener { v, focused ->
                v.background = if (focused) {
                    Theme.outline(Theme.SURFACE_3, 12f, 2f, Theme.FOCUS_RING, ctx)
                } else {
                    Theme.outline(Theme.SURFACE_2, 12f, 1f, Theme.STROKE, ctx)
                }
            }
            setOnEditorActionListener { _, actionId, event ->
                val enter = event != null &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                    search(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        searchRow.addView(
            field,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val go = Ui.actionButton(ctx, "بحث")
        go.setOnClickListener { search(field.text.toString()) }
        searchRow.addView(
            go,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Theme.dp(ctx, 12) }
        )
        outer.addView(
            searchRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val suggestions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), 0,
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 14)
            )
        }
        for (query in SUGGESTIONS) {
            val chip = Ui.chip(ctx, query)
            chip.setOnClickListener {
                field.setText(query)
                field.setSelection(query.length)
                search(query)
            }
            suggestions.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Theme.dp(ctx, 10) }
            )
        }
        outer.addView(
            suggestions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Local search history (persisted; capped at Playback.MAX_SEARCHES).
        recentHolder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        outer.addView(
            recentHolder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val resultsFrame = FrameLayout(ctx)
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isFillViewport = true
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        resultsColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, 0, 0, Theme.dp(ctx, 40))
        }
        scroll.addView(
            resultsColumn,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        resultsFrame.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        state = StateView(ctx)
        resultsFrame.addView(
            state,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        outer.addView(
            resultsFrame,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        return root
    }

    override fun load() {
        // Nothing is fetched until the user submits a query.
        rebuildRecent()
        if (prefs.lastSearch.isNotBlank()) {
            search(prefs.lastSearch)
        } else {
            state.empty("اكتب اسم فيلم أو مسلسل في الأعلى ثم اضغط «بحث».\nيمكنك أيضًا تجربة إحدى الاقتراحات.")
        }
    }

    override fun onShow() {
        rebuildRecent()
    }

    /**
     * Recent queries, persisted locally. CENTER repeats a query; a long press
     * removes it; the last chip clears the whole list. No personal data beyond
     * the query text itself is stored.
     */
    private fun rebuildRecent() {
        if (!::recentHolder.isInitialized) return
        val queries = store.searches(Playback.MAX_SEARCHES)
        recentHolder.removeAllViews()
        if (queries.isEmpty()) {
            recentHolder.visibility = View.GONE
            return
        }
        recentHolder.visibility = View.VISIBLE
        recentHolder.addView(
            Ui.text(ctx, "آخر ما بحثت عنه", Theme.TINY, Theme.TEXT_FAINT, maxLines = 1).apply {
                setPadding(
                    Theme.dp(ctx, Theme.SCREEN_HPAD), 0,
                    Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 6)
                )
            }
        )

        val scroller = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            setPadding(0, 0, 0, Theme.dp(ctx, 12))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), 0,
                Theme.dp(ctx, Theme.SCREEN_HPAD), 0
            )
        }

        queries.forEach { query ->
            val chip = Ui.chip(ctx, query)
            chip.setOnClickListener {
                field.setText(query)
                field.setSelection(query.length)
                search(query)
            }
            chip.setOnLongClickListener {
                store.removeSearch(query)
                rebuildRecent()
                true
            }
            row.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Theme.dp(ctx, 10) }
            )
        }

        val clear = Ui.chip(ctx, "مسح سجل البحث")
        clear.setOnClickListener {
            store.clearSearches()
            host.toast("تم مسح سجل البحث")
            rebuildRecent()
        }
        row.addView(clear)

        scroller.addView(
            row,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        recentHolder.addView(
            scroller,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun search(raw: String) {
        val query = raw.trim()
        if (query.isEmpty()) {
            state.empty("اكتب اسم فيلم أو مسلسل أولًا، ثم اضغط «بحث».")
            return
        }
        prefs.lastSearch = query
        store.addSearch(query)
        rebuildRecent()
        activeQuery = query
        currentPage = 0
        hasNext = false
        loading = false
        resultCount = 0
        moreRow = null
        resultsColumn.removeAllViews()
        loadPage(1, initial = true)
    }

    private fun loadPage(target: Int, initial: Boolean) {
        if (loading || target < 1) return
        loading = true
        if (initial) {
            state.loading("جارٍ البحث عن «$activeQuery»…")
        } else if (moreRow != null) {
            moreRow?.getChildAt(0)?.let { (it as? TextView)?.text = "جارٍ التحميل…" }
        }
        launch {
            try {
                val result = repo.search(activeQuery, target)
                if (target != currentPage + 1 && !initial) return@launch
                currentPage = target
                hasNext = result.hasNext
                loading = false
                appendPage(result.cards, target, initial)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                loading = false
                if (initial) {
                    state.error(errorText(e)) { loadPage(1, initial = true) }
                } else {
                    host.toast(errorText(e).lineSequence().firstOrNull().orEmpty())
                    moreRow?.getChildAt(0)?.let { (it as? TextView)?.text = "المزيد من النتائج" }
                }
            }
        }
    }

    private fun appendPage(cards: List<Card>, page: Int, initial: Boolean) {
        moreRow?.let { resultsColumn.removeView(it) }
        moreRow = null

        if (cards.isEmpty() && page == 1) {
            state.empty("لا توجد نتائج مطابقة لـ «$activeQuery».\nجرّب كلمة أخرى أو ابحث باسم المسلسل فقط.")
            return
        }
        if (cards.isNotEmpty()) {
            resultCount += cards.size
            val suffix = if (page > 1) "  •  صفحة $page" else ""
            resultsColumn.addView(
                pageHeader(
                    if (page == 1) "نتائج «$activeQuery»" else "صفحة $page",
                    "$resultCount نتيجة$suffix"
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            val grid: CardGrid = newGrid(portrait = true, cardWidthDp = 156)
            grid.setCards(cards, images)
            resultsColumn.addView(
                grid,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            if (initial) {
                grid.post { if (grid.isAttachedToWindow) Focus.focusIn(grid) }
            }
        }

        if (hasNext) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                gravity = Gravity.CENTER
                setPadding(
                    Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 12),
                    Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 28)
                )
            }
            val more = Ui.actionButton(ctx, "المزيد من النتائج", accent = false)
            more.setOnClickListener { loadPage(currentPage + 1, initial = false) }
            row.addView(more)
            moreRow = row
            resultsColumn.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        } else if (cards.isNotEmpty()) {
            resultsColumn.addView(
                Ui.text(ctx, "نهاية النتائج", Theme.SMALL, Theme.TEXT_FAINT, maxLines = 1).apply {
                    gravity = Gravity.CENTER
                    setPadding(
                        Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 18),
                        Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 30)
                    )
                }
            )
        }

        state.hide()
    }

    private companion object {
        /** Verified non-empty queries against the live site. */
        val SUGGESTIONS = listOf("بيت بابا", "WWE", "Wildwood")
    }
}

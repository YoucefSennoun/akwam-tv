package tv.akwam.client.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Persistent top navigation. It floats over the content (so the home hero can
 * bleed underneath it) and every item is reachable with the D-pad.
 */
class TopBar(context: Context) : LinearLayout(context) {

    enum class Section { HOME, MOVIES, SERIES, SHOWS, RECENT, SEARCH, FAVORITES, HISTORY, SETTINGS }

    var onSection: ((Section) -> Unit)? = null

    private val order = listOf(
        Section.HOME to "الرئيسية",
        Section.MOVIES to "أفلام",
        Section.SERIES to "مسلسلات",
        Section.SHOWS to "تلفزيون",
        Section.RECENT to "جديد",
        Section.SEARCH to "بحث",
        Section.FAVORITES to "مفضلتي",
        Section.HISTORY to "السجل",
        Section.SETTINGS to "الإعدادات"
    )
    private val chips = LinkedHashMap<Section, TextView>()

    var active: Section = Section.HOME
        set(value) {
            field = value
            chips.forEach { (section, chip) -> style(chip, section, chip.hasFocus()) }
        }

    init {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF0B0B0E.toInt(), 0xF20B0B0E.toInt(), 0x000B0B0E)
        )
        setPadding(
            Theme.dp(context, Theme.SCREEN_HPAD), 0,
            Theme.dp(context, Theme.SCREEN_HPAD), 0
        )

        val logo = TextView(context).apply {
            text = "أكوام"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
            setTextColor(Theme.ACCENT)
            typeface = Theme.bold
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        addView(
            logo,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = Theme.dp(context, 22) }
        )

        order.forEach { (section, label) ->
            val chip = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Theme.medium
                includeFontPadding = false
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                setPadding(
                    Theme.dp(context, 13), Theme.dp(context, 9),
                    Theme.dp(context, 13), Theme.dp(context, 9)
                )
                setOnFocusChangeListener { v, focused ->
                    style(v as TextView, section, focused)
                }
                setOnClickListener { onSection?.invoke(section) }
            }
            chips[section] = chip
            addView(
                chip,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = Theme.dp(context, 1) }
            )
        }

        chips.forEach { (section, chip) -> style(chip, section, false) }
    }

    private fun style(chip: TextView, section: Section, focused: Boolean) {
        val isActive = section == active
        when {
            focused -> {
                chip.setTextColor(Color.BLACK)
                chip.background = Theme.pill(context, Color.WHITE)
            }
            isActive -> {
                chip.setTextColor(Theme.TEXT)
                chip.background = Theme.pill(context, Theme.ACCENT_SOFT)
            }
            else -> {
                chip.setTextColor(Theme.TEXT_DIM)
                chip.background = null
            }
        }
    }
}

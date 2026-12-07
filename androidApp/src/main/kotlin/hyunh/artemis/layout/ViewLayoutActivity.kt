package hyunh.artemis.layout

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import hyunh.artemis.R

/**
 * Layout scenario screen built with the View system only. It does not use Compose, so its window has no Compose root.
 *
 * Shows Views with differing attributes, overlapping and tiny elements, and elements scrolled out of view, and can open
 * separate windows (AlertDialog, PopupWindow).
 */
class ViewLayoutActivity : Activity() {
    private var popup: PopupWindow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_view_layout)

        val horizontal = findViewById<LinearLayout>(R.id.scroll_horizontal_items)
        repeat(SCROLL_ITEMS) { horizontal.addView(item("H$it", width = dp(120))) }

        val vertical = findViewById<LinearLayout>(R.id.scroll_vertical_items)
        repeat(SCROLL_ITEMS) { vertical.addView(item("V$it", width = ViewGroup.LayoutParams.MATCH_PARENT)) }
        // Start scrolled to about the middle, so there are items out of view both above and below.
        val verticalScroll = findViewById<ScrollView>(R.id.scroll_vertical)
        verticalScroll.post { verticalScroll.scrollTo(0, dp(ITEM_HEIGHT_DP) * (SCROLL_ITEMS / 2 - 1)) }

        findViewById<Button>(R.id.show_dialog).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("AlertDialog")
                .setMessage("A separate window on top of the activity.")
                .setPositiveButton("Close", null)
                .show()
        }
        findViewById<Button>(R.id.show_popup).setOnClickListener { anchor ->
            popup?.dismiss()
            val content = TextView(this).apply {
                text = "PopupWindow (tap outside to close)"
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setBackgroundColor(Color.rgb(0xFF, 0xF9, 0xC4))
            }
            popup = PopupWindow(
                content,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                true,
            ).apply {
                elevation = dp(8).toFloat()
                showAsDropDown(anchor)
            }
        }
    }

    override fun onDestroy() {
        popup?.dismiss()
        popup = null
        super.onDestroy()
    }

    private fun item(label: String, width: Int) = TextView(this).apply {
        text = label
        gravity = android.view.Gravity.CENTER
        setBackgroundColor(if (label.drop(1).toInt() % 2 == 0) Color.rgb(0xE8, 0xEA, 0xF6) else Color.rgb(0xC5, 0xCA, 0xE9))
        layoutParams = LinearLayout.LayoutParams(width, dp(ITEM_HEIGHT_DP))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        const val SCROLL_ITEMS = 12
        const val ITEM_HEIGHT_DP = 48
    }
}

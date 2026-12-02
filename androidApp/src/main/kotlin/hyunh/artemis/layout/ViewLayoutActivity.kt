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
 * View 시스템만으로 된 레이아웃 시나리오 화면. Compose를 쓰지 않으므로 창에 Compose 루트가 없다.
 *
 * 속성이 서로 다른 View, 겹친 요소와 아주 작은 요소, 스크롤로 밖에 나간 요소를 보여 주고, 별도 창(AlertDialog,
 * PopupWindow)을 띄울 수 있다.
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
        // 처음부터 가운데쯤으로 내려 두어, 위아래 모두 밖에 나간 항목이 생기게 한다.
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

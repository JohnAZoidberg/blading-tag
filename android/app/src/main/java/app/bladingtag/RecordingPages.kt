package app.bladingtag

import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import android.widget.ViewFlipper
import kotlin.math.abs

/** Live readings, time and scrollable details with horizontal swipe navigation. */
class RecordingPages(context: Context, summary: LiveStats, details: View) : ViewFlipper(context) {
    private val lapPage = summary.lapPage
    var onPageChanged: () -> Unit = {}
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var gesture = Direction.UNDECIDED
    private var childHandlesGesture = false

    private enum class Direction { UNDECIDED, HORIZONTAL, VERTICAL }

    init {
        val padding = (20 * resources.displayMetrics.density).toInt()
        addView(summary)
        addView(summary.timePage)
        addView(ScrollView(context).apply {
            setPadding(padding, padding, padding, padding)
            addView(details)
        })
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        childHandlesGesture = disallowIntercept
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) childHandlesGesture = false
        if (childHandlesGesture) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                gesture = Direction.UNDECIDED
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - startX)
                val dy = abs(event.y - startY)
                if (gesture == Direction.UNDECIDED && maxOf(dx, dy) > slop) {
                    gesture = if (dx > dy) Direction.HORIZONTAL else Direction.VERTICAL
                    if (gesture == Direction.HORIZONTAL) {
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                }
            }
            MotionEvent.ACTION_UP -> if (gesture == Direction.HORIZONTAL) {
                val dx = event.x - startX
                if (abs(dx) > 3 * slop) showPage(displayedChild + if (dx < 0) 1 else -1)
                return true
            }
        }
        if (gesture != Direction.HORIZONTAL) super.dispatchTouchEvent(event)
        return true
    }

    val showingDetails get() = displayedChild == childCount - 1

    /** Preserve the visible page when laps are first detected, including during a swipe to details. */
    fun updateLaps(rec: RecorderService.Recording?) {
        val show = !rec?.lapDetector?.laps.isNullOrEmpty()
        if (show == (lapPage.parent === this)) return
        val visible = currentView
        if (show) addView(lapPage, 1) else removeView(lapPage)
        displayedChild = indexOfChild(visible).coerceAtLeast(0)
    }

    private fun showPage(page: Int) {
        if (page !in 0 until childCount || displayedChild == page) return
        displayedChild = page
        onPageChanged()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = true
        if (!showingDetails) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (displayedChild > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when {
            action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && !showingDetails -> showPage(displayedChild + 1)
            action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && displayedChild > 0 -> showPage(displayedChild - 1)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}

package fpv.agroguardian.ui.video

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/** Shrinks itself to the largest size with the given aspect ratio that fits its parent (letterboxing). */
class AspectFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private var ratio = 4f / 3f

    fun setAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val next = width.toFloat() / height
        if (next != ratio) {
            ratio = next
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = View.MeasureSpec.getSize(widthMeasureSpec)
        val maxHeight = View.MeasureSpec.getSize(heightMeasureSpec)
        var width = maxWidth
        var height = (width / ratio).toInt()
        if (height > maxHeight) {
            height = maxHeight
            width = (height * ratio).toInt()
        }
        super.onMeasure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
    }
}

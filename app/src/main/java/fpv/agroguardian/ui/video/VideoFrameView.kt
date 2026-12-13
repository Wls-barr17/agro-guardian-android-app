package fpv.agroguardian.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Draws the latest MJPEG frame from the analyzer, scaled to fit and centered (letterboxed).
 * Frames arrive from a background flow; only the newest one is kept, so a slow screen never
 * builds up a backlog (it simply skips frames).
 */
class VideoFrameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private var frame: Bitmap? = null

    /** Frames drawn since the last call to [takeFrameCount], to show the real on-screen FPS. */
    private var drawnFrames = 0

    /**
     * Must be called on the main thread. The previous frame is left to the garbage collector rather
     * than recycled: with hardware rendering, the render thread may still be drawing it.
     */
    fun setFrame(bitmap: Bitmap) {
        frame = bitmap
        drawnFrames++
        invalidate()
    }

    fun clear() {
        frame = null
        invalidate()
    }

    fun hasFrame(): Boolean = frame != null

    /** A copy of the current frame for "Capturar". */
    fun snapshot(): Bitmap? = frame?.takeUnless { it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)

    fun takeFrameCount(): Int = drawnFrames.also { drawnFrames = 0 }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = frame ?: return
        if (bitmap.isRecycled) return
        val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val drawWidth = bitmap.width * scale
        val drawHeight = bitmap.height * scale
        val left = (width - drawWidth) / 2f
        val top = (height - drawHeight) / 2f
        target.set(left, top, left + drawWidth, top + drawHeight)
        canvas.drawBitmap(bitmap, null, target, paint)
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }
}

package fpv.agroguardian.ui.events

import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import fpv.agroguardian.R
import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.data.EventCategory
import fpv.agroguardian.data.ReviewStatus
import fpv.agroguardian.data.Severity

/** Icon, colors and badge of an event, shared by the dashboard and the history list. */
object EventStyle {

    fun color(context: Context, event: DetectionEvent): Int = context.getColor(
        when {
            event.severity.isAlert -> R.color.alert_red
            event.severity == Severity.MEDIUM -> R.color.pending_orange
            event.category == EventCategory.ANIMAL -> R.color.accent_green
            else -> R.color.text_secondary
        },
    )

    fun applyIcon(context: Context, event: DetectionEvent, frame: View, icon: ImageView) {
        icon.setImageResource(
            when (event.category) {
                EventCategory.ANIMAL -> R.drawable.ic_cow_logo
                EventCategory.PERSON, EventCategory.INTRUSION -> if (event.severity.isAlert) R.drawable.ic_warning else R.drawable.ic_person
                EventCategory.VEHICLE -> R.drawable.ic_drone
                EventCategory.CAPTURE -> R.drawable.ic_camera
                EventCategory.OTHER -> R.drawable.ic_check
            },
        )
        icon.setColorFilter(color(context, event))
        frame.setBackgroundResource(
            when {
                event.severity.isAlert -> R.drawable.bg_status_alert
                event.category == EventCategory.ANIMAL -> R.drawable.bg_circle_success
                else -> R.drawable.bg_circle_neutral
            },
        )
    }

    fun applyBadge(context: Context, event: DetectionEvent, badge: TextView) {
        badge.text = event.reviewStatus.label
        val (text, background) = when (event.reviewStatus) {
            ReviewStatus.PENDING -> R.color.pending_orange to R.drawable.bg_status_pending
            ReviewStatus.REVIEWED -> R.color.accent_green to R.drawable.bg_status_flying
            ReviewStatus.DISMISSED -> R.color.text_secondary to R.drawable.bg_circle_neutral_rect
        }
        badge.setTextColor(context.getColor(text))
        badge.setBackgroundResource(background)
    }
}

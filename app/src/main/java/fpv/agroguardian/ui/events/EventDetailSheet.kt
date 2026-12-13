package fpv.agroguardian.ui.events

import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import fpv.agroguardian.AppContainer
import fpv.agroguardian.R
import fpv.agroguardian.data.EventSource
import fpv.agroguardian.data.ReviewStatus
import fpv.agroguardian.databinding.SheetEventDetailBinding
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.decodeJpeg
import fpv.agroguardian.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bottom sheet with an event's snapshot and details, and the review actions. */
object EventDetailSheet {

    fun show(activity: AppCompatActivity, container: AppContainer, eventId: Long, onChanged: () -> Unit) {
        activity.lifecycleScope.launch {
            val (event, bitmap) = withContext(Dispatchers.IO) {
                val event = container.events.get(eventId)
                val bitmap = if (event?.hasSnapshot == true) container.events.snapshot(eventId)?.let { decodeJpeg(it, 1280) } else null
                event to bitmap
            }
            if (event == null) return@launch
            val binding = SheetEventDetailBinding.inflate(activity.layoutInflater)
            val dialog = BottomSheetDialog(activity)
            dialog.setContentView(binding.root)
            // The sheet shows detection images: keep it out of screenshots when the app does.
            if (container.settings.blockScreenshots) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

            with(binding) {
                tvSeverity.text = event.severity.label
                val alert = event.severity.isAlert
                tvSeverity.setTextColor(activity.getColor(if (alert) R.color.alert_red else R.color.accent_green))
                tvSeverity.setBackgroundResource(if (alert) R.drawable.bg_status_alert else R.drawable.bg_status_flying)
                EventStyle.applyBadge(activity, event, tvReview)
                tvDemo.visibility = if (event.isDemo) View.VISIBLE else View.GONE
                tvTitle.text = event.title
                tvDescription.text = event.description ?: "Sin descripción"
                tvDate.text = Formats.dateTime(event.createdAt)
                tvCategory.text = listOfNotNull(event.category.label, event.label).joinToString(" · ")
                tvConfidence.text = event.confidence?.let { "${(it * 100).toInt()} %" } ?: "—"
                tvCount.text = event.objectCount?.toString() ?: "—"
                tvCoordinates.text = if (event.latitude == null || event.longitude == null) "—"
                else Formats.coordinates(event.latitude, event.longitude)
                tvSource.text = when (event.source) {
                    EventSource.ANALYZER -> "Analizador IA"
                    EventSource.MANUAL -> "Captura manual"
                    EventSource.DEMO -> "Datos de ejemplo"
                }
                if (bitmap != null) {
                    ivSnapshot.setImageBitmap(bitmap)
                    ivSnapshot.visibility = View.VISIBLE
                }

                btnReviewed.text = if (event.reviewStatus == ReviewStatus.REVIEWED) "Marcar pendiente" else "Marcar revisado"
                btnReviewed.setOnClickListener {
                    val next = if (event.reviewStatus == ReviewStatus.REVIEWED) ReviewStatus.PENDING else ReviewStatus.REVIEWED
                    update(activity, dialog, onChanged) { container.events.setReview(event.id, next) }
                }
                btnDismiss.isEnabled = event.reviewStatus != ReviewStatus.DISMISSED
                btnDismiss.setOnClickListener {
                    update(activity, dialog, onChanged) { container.events.setReview(event.id, ReviewStatus.DISMISSED) }
                }
                btnDelete.setOnClickListener {
                    AlertDialog.Builder(activity)
                        .setMessage("¿Eliminar este evento y su captura? No se puede deshacer.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Eliminar") { _, _ ->
                            update(activity, dialog, onChanged) {
                                container.events.delete(event.id).also { deleted ->
                                    if (deleted) container.audit.record(null, "EVENT_DELETED", "evento ${event.id}")
                                }
                            }
                        }
                        .show()
                }
            }
            dialog.setOnDismissListener { bitmap?.recycle() }
            dialog.show()
        }
    }

    private fun update(activity: AppCompatActivity, dialog: BottomSheetDialog, onChanged: () -> Unit, action: () -> Boolean) {
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching(action).getOrDefault(false) }
            if (!ok) activity.toast("No se pudo actualizar el evento")
            dialog.dismiss()
            onChanged()
        }
    }
}

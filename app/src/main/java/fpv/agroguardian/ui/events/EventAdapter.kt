package fpv.agroguardian.ui.events

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.databinding.ItemEventBinding
import fpv.agroguardian.util.Formats

/** History list rows. */
class EventAdapter(private val onClick: (DetectionEvent) -> Unit) :
    ListAdapter<DetectionEvent, EventAdapter.Holder>(Diff) {

    class Holder(val binding: ItemEventBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemEventBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val event = getItem(position)
        val context = holder.itemView.context
        with(holder.binding) {
            title.text = event.title
            val confidence = event.confidence?.let { " · ${(it * 100).toInt()} %" }.orEmpty()
            meta.text = buildString {
                append(event.category.label)
                append(" · ")
                append(event.severity.label.lowercase())
                append(confidence)
                append(" · ")
                append(Formats.relative(event.createdAt))
                append('\n')
                append(Formats.coordinates(event.latitude, event.longitude))
                if (event.isDemo) append(" · DEMO")
            }
            stripe.setBackgroundColor(EventStyle.color(context, event))
            EventStyle.applyIcon(context, event, iconFrame, icon)
            EventStyle.applyBadge(context, event, badge)
            root.setOnClickListener { onClick(event) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<DetectionEvent>() {
        override fun areItemsTheSame(old: DetectionEvent, new: DetectionEvent) = old.id == new.id
        override fun areContentsTheSame(old: DetectionEvent, new: DetectionEvent) = old == new
    }
}

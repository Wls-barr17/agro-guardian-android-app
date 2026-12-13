package fpv.agroguardian.ui.events

import android.os.Bundle
import android.view.View
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import fpv.agroguardian.R
import fpv.agroguardian.data.CategoryFilter
import fpv.agroguardian.data.EventFilter
import fpv.agroguardian.data.ReviewStatus
import fpv.agroguardian.databinding.ActivityEventsBinding
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.util.applySystemBarPadding
import fpv.agroguardian.util.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Event history with category chips, text search and a review-status filter. Updates live during a flight. */
class EventsActivity : SecureActivity() {
    private lateinit var binding: ActivityEventsBinding
    private val adapter = EventAdapter { event ->
        EventDetailSheet.show(this, container, event.id) { reload() }
    }
    private var filter = EventFilter()
    private var searchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityEventsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        bindBottomNavigation(EventsActivity::class.java)

        binding.eventList.layoutManager = LinearLayoutManager(this)
        binding.eventList.adapter = adapter
        buildChips()
        binding.eventSearch.doAfterTextChanged { text ->
            // Debounce typing so the database is queried once the user pauses.
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(250)
                filter = filter.copy(search = text?.toString().orEmpty())
                reload()
            }
        }
        binding.eventReviewFilter.setOnClickListener { chooseReviewFilter() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.live.alertsThisFlight.collect { reload() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.live.flight.collect { flight ->
                    binding.tvLiveBadge.setTextColor(getColor(if (flight != null) R.color.accent_green else R.color.text_muted))
                    binding.tvLiveBadge.contentDescription = if (flight != null) "Vuelo en curso" else "Sin vuelo"
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isReady) reload()
    }

    private fun buildChips() {
        val group: RadioGroup = binding.eventFilters
        CategoryFilter.entries.forEach { category ->
            val chip = RadioButton(this).apply {
                id = View.generateViewId()
                text = category.label
                buttonDrawable = null
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(getColorStateList(R.color.chip_text))
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                isChecked = category == filter.category
                setPadding(dp(14), 0, dp(14), 0)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        filter = filter.copy(category = category)
                        reload()
                    }
                }
            }
            group.addView(chip, RadioGroup.LayoutParams(RadioGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                setMargins(dp(4), 0, dp(4), 0)
            })
        }
    }

    private fun chooseReviewFilter() {
        val options = arrayOf("Todos los estados", "Pendientes", "Revisados", "Falsos positivos")
        val values = arrayOf(null, ReviewStatus.PENDING, ReviewStatus.REVIEWED, ReviewStatus.DISMISSED)
        AlertDialog.Builder(this)
            .setTitle("Estado de revisión")
            .setSingleChoiceItems(options, values.indexOf(filter.review)) { dialog, which ->
                filter = filter.copy(review = values[which])
                binding.ivReviewFilter.setColorFilter(getColor(if (filter.review == null) R.color.text_primary else R.color.accent_green))
                dialog.dismiss()
                reload()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun reload() {
        val current = filter
        lifecycleScope.launch {
            val events = withContext(Dispatchers.IO) { container.events.find(current) }
            adapter.submitList(events)
            binding.tvEmpty.visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
        }
    }
}

package com.dahuatv.viewer.ui

import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ActiveSourceType
import com.dahuatv.viewer.data.AppState
import com.dahuatv.viewer.data.CameraSlotRef
import com.dahuatv.viewer.data.ChannelTitlesCache
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.CustomView
import com.dahuatv.viewer.databinding.ActivityCustomViewEditorBinding
import com.dahuatv.viewer.network.DahuaLanClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class CustomViewEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCustomViewEditorBinding
    private lateinit var repository: ConfigRepository
    private lateinit var appState: AppState

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var editingViewId: String? = null
    private var selectedMode: GridMode = GridMode.QUAD
    private val slotList = MutableList<CameraSlotRef?>(16) { null }
    private val slotButtons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomViewEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        appState = repository.loadAppState()
        editingViewId = intent.getStringExtra(EXTRA_VIEW_ID)

        val existing = editingViewId?.let { appState.findCustomView(it) }
        if (existing != null) {
            binding.etViewName.setText(existing.name)
            selectedMode = if (existing.gridMode == GridMode.SINGLE) GridMode.QUAD else existing.gridMode
            existing.normalizedSlots().forEachIndexed { idx, ref ->
                if (idx < slotList.size) slotList[idx] = ref
            }
        } else {
            val nextNum = appState.customViews.size + 1
            binding.etViewName.setText("Vista $nextNum")
            // Default to 16 if total channels across DVRs > 8, else 8 if > 4, else 4
            val totalAvailable = appState.dvrs.sumOf { it.totalChannels }
            selectedMode = when {
                totalAvailable > 8 -> GridMode.SIXTEEN
                totalAvailable > 4 -> GridMode.EIGHT
                else -> GridMode.QUAD
            }
        }

        setupListeners()
        updateSizeButtons()
        rebuildVisualGrid(focusSlotIndex = 0)
        prefetchMissingTitles()
    }

    private fun setupListeners() {
        binding.btnSize4.setOnClickListener { changeGridSize(GridMode.QUAD) }
        binding.btnSize8.setOnClickListener { changeGridSize(GridMode.EIGHT) }
        binding.btnSize16.setOnClickListener { changeGridSize(GridMode.SIXTEEN) }

        binding.btnAutoFill.setOnClickListener { autoFillAllDvrs() }
        binding.btnClearAll.setOnClickListener {
            for (i in slotList.indices) slotList[i] = null
            refreshSlotLabels()
            Toast.makeText(this, "Cuadros limpiados", Toast.LENGTH_SHORT).show()
        }

        binding.btnCancel.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        binding.btnSaveOnly.setOnClickListener { saveView(openImmediately = false) }
        binding.btnSaveAndOpen.setOnClickListener { saveView(openImmediately = true) }
    }

    private fun changeGridSize(mode: GridMode) {
        if (selectedMode == mode) return
        selectedMode = mode
        updateSizeButtons()
        rebuildVisualGrid(focusSlotIndex = null)
    }

    private fun updateSizeButtons() {
        binding.btnSize4.isSelected = selectedMode == GridMode.QUAD
        binding.btnSize8.isSelected = selectedMode == GridMode.EIGHT
        binding.btnSize16.isSelected = selectedMode == GridMode.SIXTEEN
    }

    /**
     * Fills the current grid sequentially across all configured DVRs
     * (e.g., for two 8-ch DVRs in 16-cam mode: slots 1-8 = DVR 1, slots 9-16 = DVR 2).
     */
    private fun autoFillAllDvrs() {
        val allRefs = mutableListOf<CameraSlotRef>()
        appState.dvrs.forEach { dvr ->
            for (ch in 1..dvr.totalChannels) {
                allRefs.add(CameraSlotRef(dvrId = dvr.id, channel = ch))
            }
        }
        val count = selectedMode.cameraCount
        for (i in 0 until count) {
            slotList[i] = allRefs.getOrNull(i)
        }
        refreshSlotLabels()
        Toast.makeText(
            this,
            "Auto-completadas ${minOf(allRefs.size, count)} cámaras de ${appState.dvrs.size} DVR(s)",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun rebuildVisualGrid(focusSlotIndex: Int?) {
        binding.gridPreviewContainer.removeAllViews()
        slotButtons.clear()

        val rows = selectedMode.rows
        val cols = selectedMode.columns
        val marginPx = (4 * resources.displayMetrics.density).toInt()
        val textSizeSp = when (selectedMode) {
            GridMode.QUAD -> 14f
            GridMode.EIGHT -> 12.5f
            else -> 11f
        }

        var cellIndex = 0
        for (r in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            for (c in 0 until cols) {
                val cellParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }

                if (selectedMode == GridMode.EIGHT && cellIndex == 8) {
                    val infoPreview = TextView(this).apply {
                        layoutParams = cellParams
                        setBackgroundResource(R.drawable.bg_badge_dark)
                        gravity = Gravity.CENTER
                        text = "Reloj / Estado\n(Cuadro fijo)"
                        setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    }
                    rowLayout.addView(infoPreview)
                } else {
                    val currentSlotIdx = cellIndex
                    val btn = Button(this).apply {
                        layoutParams = cellParams
                        setBackgroundResource(R.drawable.bg_hud_button)
                        setTextColor(ContextCompat.getColorStateList(context, R.color.hud_button_text))
                        isAllCaps = false
                        gravity = Gravity.CENTER
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                        val pad = (6 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, pad)
                        setOnClickListener { openSlotPicker(currentSlotIdx) }
                    }
                    slotButtons.add(btn)
                    rowLayout.addView(btn)
                }
                cellIndex++
            }
            binding.gridPreviewContainer.addView(rowLayout)
        }

        refreshSlotLabels()

        if (focusSlotIndex != null && focusSlotIndex in slotButtons.indices) {
            slotButtons[focusSlotIndex].post { slotButtons[focusSlotIndex].requestFocus() }
        }
    }

    private fun refreshSlotLabels() {
        for (i in slotButtons.indices) {
            val btn = slotButtons[i]
            val ref = slotList.getOrNull(i)
            val dvr = ref?.let { appState.findDvr(it.dvrId) }
            if (ref != null && dvr != null) {
                val title = ChannelTitlesCache.get(dvr.id, ref.channel)
                btn.isSelected = true
                btn.text = if (!title.isNullOrBlank()) {
                    "#${i + 1}  ${dvr.name}\nCH ${ref.channel} • $title"
                } else {
                    "#${i + 1}  ${dvr.name}\nCámara ${ref.channel}"
                }
            } else {
                btn.isSelected = false
                btn.text = "#${i + 1}\n+ Elegir cámara"
            }
        }
    }

    private fun openSlotPicker(slotIdx: Int) {
        val labels = mutableListOf<String>()
        val refs = mutableListOf<CameraSlotRef?>()

        labels.add("— Vacío (sin cámara) —")
        refs.add(null)

        appState.dvrs.forEach { dvr ->
            for (ch in 1..dvr.totalChannels) {
                val title = ChannelTitlesCache.get(dvr.id, ch)
                val suffix = if (!title.isNullOrBlank()) " — $title" else ""
                labels.add("${dvr.name}  •  CH $ch$suffix")
                refs.add(CameraSlotRef(dvrId = dvr.id, channel = ch))
            }
        }

        val currentRef = slotList.getOrNull(slotIdx)
        val checkedIdx = refs.indexOfFirst { it == currentRef }.coerceAtLeast(0)

        AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Cuadro #${slotIdx + 1} — Elegir cámara")
            .setSingleChoiceItems(labels.toTypedArray(), checkedIdx) { dialog, which ->
                slotList[slotIdx] = refs[which]
                refreshSlotLabels()
                dialog.dismiss()
                slotButtons.getOrNull(slotIdx)?.post { slotButtons[slotIdx].requestFocus() }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveView(openImmediately: Boolean) {
        val name = binding.etViewName.text?.toString()?.trim().orEmpty()
        if (name.isBlank()) {
            Toast.makeText(this, "Ingresá un nombre para la vista.", Toast.LENGTH_SHORT).show()
            binding.etViewName.requestFocus()
            return
        }

        val count = selectedMode.cameraCount
        val finalSlots = List(count) { idx -> slotList[idx] }
        if (finalSlots.none { it != null }) {
            Toast.makeText(
                this,
                "Asigná al menos una cámara (o tocá «⚡ Auto-llenar»).",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val viewId = editingViewId ?: UUID.randomUUID().toString()
        val view = CustomView(
            id = viewId,
            name = name,
            gridMode = selectedMode,
            slots = finalSlots
        )
        repository.upsertCustomView(view)

        if (openImmediately) {
            repository.saveActiveSource(ActiveSourceType.CUSTOM, view.id)
            setResult(RESULT_OPEN_NOW)
        } else {
            setResult(RESULT_OK)
        }
        finish()
    }

    private fun prefetchMissingTitles() {
        appState.dvrs.forEach { dvr ->
            if (ChannelTitlesCache.getAllForDvr(dvr.id).isEmpty()) {
                uiScope.launch {
                    val titles = DahuaLanClient.fetchChannelTitles(dvr)
                    if (titles.isNotEmpty()) {
                        ChannelTitlesCache.put(dvr.id, titles)
                        refreshSlotLabels()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    companion object {
        const val EXTRA_VIEW_ID = "extra_view_id"
        const val RESULT_OPEN_NOW = 100
    }
}

package com.dahuatv.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.dahuatv.viewer.BuildConfig
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ActiveSourceType
import com.dahuatv.viewer.data.AppState
import com.dahuatv.viewer.data.CameraSlotRef
import com.dahuatv.viewer.data.ChannelTitlesCache
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.CustomView
import com.dahuatv.viewer.data.DecoderMode
import com.dahuatv.viewer.data.DvrDevice
import com.dahuatv.viewer.data.StreamQualityMode
import com.dahuatv.viewer.databinding.ActivityMainBinding
import com.dahuatv.viewer.network.DahuaLanClient
import com.dahuatv.viewer.player.CameraTileView
import com.dahuatv.viewer.player.VlcEngine
import com.dahuatv.viewer.update.AppUpdater
import com.dahuatv.viewer.update.UpdateInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: ConfigRepository
    private var appState: AppState = AppState()

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null
    private var hintJob: Job? = null
    private var titlesJob: Job? = null
    private var updateCheckJob: Job? = null

    private var activeSourceType: ActiveSourceType = ActiveSourceType.DVR
    private var activeSourceId: String = ""

    // Grid & paging state for DVR mode
    private var currentDvrGridMode: GridMode = GridMode.QUAD
    private var previousDvrGridMode: GridMode? = null
    private var currentPage: Int = 0
    private var currentSingleChannel: Int = 1

    // Fullscreen zoom state when clicking OK on a camera inside a Custom View
    private var customViewZoomedSlot: CameraSlotRef? = null

    // Global playback preferences
    private var fullscreenAudioOn: Boolean = true
    private var qualityMode: StreamQualityMode = StreamQualityMode.AUTO
    private var decoderMode: DecoderMode = DecoderMode.HYBRID
    private var fillScreen: Boolean = true

    private val activeTiles = mutableListOf<CameraTileView>()
    private var infoClockText: TextView? = null
    private var infoDateText: TextView? = null
    private var lastFocusedSlotIndex: Int = 0
    private var launchedFirstSetupAutomatically = false
    private var checkedUpdatesThisSession = false
    private var availableUpdate: UpdateInfo? = null

    private val firstSetupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val updated = repository.loadAppState()
        if (!updated.hasConfiguredDvr) {
            finish()
        }
    }

    private val managementLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // State is reloaded cleanly in onStart()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        appState = repository.loadAppState()

        setupHudControls()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        })

        if (!appState.hasConfiguredDvr) {
            launchedFirstSetupAutomatically = true
            launchFirstDvrSetup()
        }
    }

    override fun onStart() {
        super.onStart()
        appState = repository.loadAppState()
        val resolved = appState.resolveActiveSource()
        if (resolved == null) {
            if (!launchedFirstSetupAutomatically) {
                launchedFirstSetupAutomatically = true
                launchFirstDvrSetup()
            }
            return
        }
        launchedFirstSetupAutomatically = false

        val sourceChanged = (resolved.first != activeSourceType || resolved.second != activeSourceId)
        activeSourceType = resolved.first
        activeSourceId = resolved.second
        if (sourceChanged) {
            currentPage = 0
            customViewZoomedSlot = null
            previousDvrGridMode = null
            lastFocusedSlotIndex = 0
        }

        currentDvrGridMode = appState.lastGridMode
        currentSingleChannel = appState.lastChannel
        fullscreenAudioOn = appState.audioInFullscreen
        qualityMode = appState.qualityMode
        decoderMode = appState.decoderMode
        fillScreen = appState.fillScreen

        loadAllDvrTitlesAsync()
        rebuildGridAndStartStreams()
        scheduleAutoUpdateCheckIfEnabled()

        val sourceLabel = currentSourceTitle()
        showFloatingHint("$sourceLabel • OK: ampliar • Atrás / ▲: menú y cambio de DVR/Vista", 4000L)
    }

    override fun onStop() {
        super.onStop()
        stopAllTiles()
        clockJob?.cancel()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllTiles()
        uiScope.cancel()
        if (isFinishing) {
            VlcEngine.release()
        }
    }

    private fun launchFirstDvrSetup() {
        val intent = Intent(this, DvrEditorActivity::class.java).apply {
            putExtra(DvrEditorActivity.EXTRA_FIRST_SETUP, true)
        }
        firstSetupLauncher.launch(intent)
    }

    private fun currentDvr(): DvrDevice? {
        return if (activeSourceType == ActiveSourceType.DVR) {
            appState.findDvr(activeSourceId) ?: appState.dvrs.firstOrNull()
        } else {
            null
        }
    }

    private fun currentCustomView(): CustomView? {
        return if (activeSourceType == ActiveSourceType.CUSTOM) {
            appState.findCustomView(activeSourceId)
        } else {
            null
        }
    }

    private fun isSingleCameraFullscreen(): Boolean {
        return (activeSourceType == ActiveSourceType.DVR && currentDvrGridMode == GridMode.SINGLE) ||
            (activeSourceType == ActiveSourceType.CUSTOM && customViewZoomedSlot != null)
    }

    private fun currentSourceTitle(): String {
        return when (activeSourceType) {
            ActiveSourceType.DVR -> currentDvr()?.name ?: "DVR"
            ActiveSourceType.CUSTOM -> currentCustomView()?.name ?: "Vista"
        }
    }

    private fun orderedHudButtons(): List<Button> = listOf(
        binding.btnSource,
        binding.btnEditCustomView,
        binding.btnGrid1,
        binding.btnGrid4,
        binding.btnGrid8,
        binding.btnGrid16,
        binding.btnPrevPage,
        binding.btnNextPage,
        binding.btnAspect,
        binding.btnQuality,
        binding.btnAudio,
        binding.btnUpdate,
        binding.btnReconnect,
        binding.btnSettings,
        binding.btnExit
    )

    private fun setupHudControls() {
        binding.btnSource.setOnClickListener {
            showSourceSwitcherDialog()
        }

        binding.btnEditCustomView.setOnClickListener {
            val view = currentCustomView() ?: return@setOnClickListener
            hideHud()
            val intent = Intent(this, CustomViewEditorActivity::class.java).apply {
                putExtra(CustomViewEditorActivity.EXTRA_VIEW_ID, view.id)
            }
            managementLauncher.launch(intent)
        }

        binding.btnGrid1.setOnClickListener {
            previousDvrGridMode = null
            val focusedCh = activeTiles.getOrNull(lastFocusedSlotIndex)?.channel ?: currentSingleChannel
            switchDvrGridMode(GridMode.SINGLE, preferredChannel = focusedCh)
            hideHud()
        }
        binding.btnGrid4.setOnClickListener {
            previousDvrGridMode = null
            switchDvrGridMode(GridMode.QUAD)
            hideHud()
        }
        binding.btnGrid8.setOnClickListener {
            previousDvrGridMode = null
            switchDvrGridMode(GridMode.EIGHT)
            hideHud()
        }
        binding.btnGrid16.setOnClickListener {
            previousDvrGridMode = null
            switchDvrGridMode(GridMode.SIXTEEN)
            hideHud()
        }

        binding.btnPrevPage.setOnClickListener {
            navigatePreviousPageOrChannel()
            updateHudState()
        }
        binding.btnNextPage.setOnClickListener {
            navigateNextPageOrChannel()
            updateHudState()
        }

        binding.btnAspect.setOnClickListener {
            fillScreen = !fillScreen
            repository.saveFillScreen(fillScreen)
            activeTiles.forEach { it.setFillScreen(fillScreen) }
            updateHudState()
            showFloatingHint(
                if (fillScreen) "Formato: Pantalla completa (16:9) guardado"
                else "Formato: Original del DVR guardado",
                2600L
            )
        }

        binding.btnQuality.setOnClickListener {
            qualityMode = qualityMode.next()
            repository.saveQualityMode(qualityMode)
            updateHudState()
            rebuildGridAndStartStreams()
            showFloatingHint("Calidad guardada: ${qualityMode.description}", 2800L)
        }

        binding.btnAudio.setOnClickListener {
            fullscreenAudioOn = !fullscreenAudioOn
            repository.saveAudioInFullscreen(fullscreenAudioOn)
            updateHudState()
            if (isSingleCameraFullscreen()) {
                rebuildGridAndStartStreams()
                showFloatingHint(
                    if (fullscreenAudioOn) "Audio activado" else "Audio silenciado",
                    2000L
                )
            }
        }

        binding.btnUpdate.setOnClickListener {
            val update = availableUpdate ?: return@setOnClickListener
            hideHud()
            UpdateDialogHelper.showUpdateAvailableDialog(this, uiScope, update)
        }

        binding.btnReconnect.setOnClickListener {
            activeTiles.forEach { it.reconnectNow() }
            hideHud()
            showFloatingHint("Reconectando cámaras…", 2200L)
        }

        binding.btnSettings.setOnClickListener {
            hideHud()
            managementLauncher.launch(Intent(this, SettingsActivity::class.java))
        }

        binding.btnExit.setOnClickListener {
            finish()
        }

        orderedHudButtons().forEach { btn ->
            btn.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    hideHud()
                    true
                } else {
                    false
                }
            }
        }
    }

    /**
     * TV-friendly quick switcher dialog for all DVRs and Custom Views.
     */
    private fun showSourceSwitcherDialog() {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        appState.dvrs.forEach { dvr ->
            val isCurrent = activeSourceType == ActiveSourceType.DVR && activeSourceId == dvr.id
            val mark = if (isCurrent) "✓ " else "   "
            labels.add("${mark}📹 ${dvr.name}  (${dvr.host} • ${dvr.totalChannels} cám)")
            actions.add {
                activeSourceType = ActiveSourceType.DVR
                activeSourceId = dvr.id
                customViewZoomedSlot = null
                previousDvrGridMode = null
                currentPage = 0
                lastFocusedSlotIndex = 0
                repository.saveActiveSource(ActiveSourceType.DVR, dvr.id)
                hideHud()
                rebuildGridAndStartStreams()
                showFloatingHint("Viendo ${dvr.name} (${dvr.host})", 2600L)
            }
        }

        appState.customViews.forEach { view ->
            val isCurrent = activeSourceType == ActiveSourceType.CUSTOM && activeSourceId == view.id
            val mark = if (isCurrent) "✓ " else "   "
            labels.add("${mark}⊞ ${view.name}  (Vista ${view.gridMode.cameraCount} cám)")
            actions.add {
                activeSourceType = ActiveSourceType.CUSTOM
                activeSourceId = view.id
                customViewZoomedSlot = null
                previousDvrGridMode = null
                lastFocusedSlotIndex = 0
                repository.saveActiveSource(ActiveSourceType.CUSTOM, view.id)
                hideHud()
                rebuildGridAndStartStreams()
                showFloatingHint("Vista personalizada: ${view.name}", 2600L)
            }
        }

        labels.add("＋ Administrar DVRs (${appState.dvrs.size})…")
        actions.add {
            hideHud()
            managementLauncher.launch(Intent(this, DvrManagerActivity::class.java))
        }

        labels.add("＋ Crear / Editar Vistas personalizadas (${appState.customViews.size})…")
        actions.add {
            hideHud()
            managementLauncher.launch(Intent(this, CustomViewsActivity::class.java))
        }

        AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Cambiar DVR o Vista personalizada")
            .setItems(labels.toTypedArray()) { dialog, which ->
                dialog.dismiss()
                actions.getOrNull(which)?.invoke()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun wireHudFocusChain() {
        val visible = orderedHudButtons().filter { it.visibility == View.VISIBLE }
        if (visible.isEmpty()) return
        for (i in visible.indices) {
            val current = visible[i]
            val prev = visible[(i - 1 + visible.size) % visible.size]
            val next = visible[(i + 1) % visible.size]
            current.nextFocusLeftId = prev.id
            current.nextFocusRightId = next.id
            current.nextFocusUpId = current.id
        }
    }

    private fun scheduleAutoUpdateCheckIfEnabled() {
        if (checkedUpdatesThisSession || !appState.autoCheckUpdates) return
        checkedUpdatesThisSession = true
        updateCheckJob?.cancel()
        updateCheckJob = uiScope.launch {
            delay(3500L)
            val result = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            val info = result.getOrNull() ?: return@launch
            availableUpdate = info
            updateHudState()
            if (!isFinishing && !isDestroyed) {
                UpdateDialogHelper.showUpdateAvailableDialog(this@MainActivity, uiScope, info)
            }
        }
    }

    private fun loadAllDvrTitlesAsync() {
        titlesJob?.cancel()
        titlesJob = uiScope.launch {
            appState.dvrs.forEach { dvr ->
                launch {
                    val titles = DahuaLanClient.fetchChannelTitles(dvr)
                    if (titles.isNotEmpty()) {
                        ChannelTitlesCache.put(dvr.id, titles)
                        refreshTileLabelsFromCache()
                    }
                }
            }
        }
    }

    private fun refreshTileLabelsFromCache() {
        val isMain = effectiveMainStream()
        val showDvrPrefix = activeSourceType == ActiveSourceType.CUSTOM || appState.dvrs.size > 1
        activeTiles.forEach { tile ->
            if (!tile.isActiveCamera) return@forEach
            val dvr = appState.findDvr(tile.dvrId) ?: return@forEach
            val prefix = if (showDvrPrefix) dvr.shortTag(appState.dvrIndexOneBased(dvr.id)) else null
            val title = ChannelTitlesCache.get(dvr.id, tile.channel)
            tile.updateLabel(prefix, tile.channel, title, isMain)
        }
    }

    private fun effectiveGridMode(): GridMode {
        return when (activeSourceType) {
            ActiveSourceType.DVR -> currentDvrGridMode
            ActiveSourceType.CUSTOM -> {
                if (customViewZoomedSlot != null) GridMode.SINGLE
                else currentCustomView()?.gridMode ?: GridMode.QUAD
            }
        }
    }

    private fun effectiveMainStream(): Boolean {
        return qualityMode.useMainStream(effectiveGridMode())
    }

    private fun switchDvrGridMode(newMode: GridMode, preferredChannel: Int? = null) {
        val dvr = currentDvr() ?: return
        currentDvrGridMode = newMode
        repository.saveLastGridMode(newMode)

        if (newMode == GridMode.SINGLE) {
            val ch = (preferredChannel ?: currentSingleChannel).coerceIn(1, dvr.totalChannels)
            currentSingleChannel = ch
            repository.saveLastChannel(ch)
        } else {
            val maxPage = (totalPagesForDvr(dvr, newMode) - 1).coerceAtLeast(0)
            if (preferredChannel != null) {
                currentPage = ((preferredChannel - 1) / newMode.cameraCount).coerceIn(0, maxPage)
            } else {
                currentPage = currentPage.coerceIn(0, maxPage)
            }
        }

        rebuildGridAndStartStreams()
    }

    private fun totalPagesForDvr(dvr: DvrDevice, mode: GridMode): Int {
        if (mode == GridMode.SINGLE) return dvr.totalChannels.coerceAtLeast(1)
        return ((dvr.totalChannels + mode.cameraCount - 1) / mode.cameraCount).coerceAtLeast(1)
    }

    private fun openFullscreenFromTile(tile: CameraTileView) {
        if (!tile.isActiveCamera) {
            showFloatingHint("Cuadro sin cámara asignada", 2200L)
            return
        }
        lastFocusedSlotIndex = tile.slotIndex
        if (activeSourceType == ActiveSourceType.DVR) {
            previousDvrGridMode = currentDvrGridMode
            currentDvrGridMode = GridMode.SINGLE
            currentSingleChannel = tile.channel
            repository.saveLastChannel(tile.channel)
            hideHud()
            rebuildGridAndStartStreams()
            val dvr = currentDvr()
            val title = dvr?.let { ChannelTitlesCache.get(it.id, tile.channel) }
            val label = if (!title.isNullOrBlank()) "CH ${tile.channel} • $title" else "Cámara ${tile.channel}"
            showFloatingHint("$label • ◀ ▶ cambiar cámara • Atrás volver", 3000L)
        } else {
            customViewZoomedSlot = CameraSlotRef(dvrId = tile.dvrId, channel = tile.channel)
            hideHud()
            rebuildGridAndStartStreams()
            val dvr = appState.findDvr(tile.dvrId)
            val title = ChannelTitlesCache.get(tile.dvrId, tile.channel)
            val prefix = dvr?.name ?: "DVR"
            val label = if (!title.isNullOrBlank()) "$prefix • CH ${tile.channel} ($title)" else "$prefix • CH ${tile.channel}"
            showFloatingHint("$label • ◀ ▶ cambiar cámara • Atrás volver a la vista", 3000L)
        }
    }

    private fun rebuildGridAndStartStreams() {
        stopAllTiles()
        clockJob?.cancel()
        infoClockText = null
        infoDateText = null
        binding.gridContainer.removeAllViews()

        val mode = effectiveGridMode()
        val rows = mode.rows
        val cols = mode.columns
        val marginPx = (2 * resources.displayMetrics.density).toInt()
        val useMain = effectiveMainStream()
        val isSingle = mode == GridMode.SINGLE
        val showDvrPrefix = activeSourceType == ActiveSourceType.CUSTOM || appState.dvrs.size > 1

        // Build list of slots to render
        val resolvedSlots: List<Pair<DvrDevice?, Int>> = when (activeSourceType) {
            ActiveSourceType.DVR -> {
                val dvr = currentDvr()
                if (dvr == null) {
                    emptyList()
                } else if (mode == GridMode.SINGLE) {
                    val ch = currentSingleChannel.coerceIn(1, dvr.totalChannels)
                    listOf(dvr to ch)
                } else {
                    val startCh = currentPage * mode.cameraCount + 1
                    (0 until mode.cameraCount).map { offset ->
                        val ch = startCh + offset
                        if (ch <= dvr.totalChannels) (dvr to ch) else (null to ch)
                    }
                }
            }
            ActiveSourceType.CUSTOM -> {
                val zoomed = customViewZoomedSlot
                if (zoomed != null) {
                    val dvr = appState.findDvr(zoomed.dvrId)
                    listOf(dvr to zoomed.channel)
                } else {
                    val view = currentCustomView()
                    val slots = view?.normalizedSlots().orEmpty()
                    slots.map { ref ->
                        if (ref == null) {
                            null to 0
                        } else {
                            val dvr = appState.findDvr(ref.dvrId)
                            if (dvr != null && ref.channel in 1..dvr.totalChannels) {
                                dvr to ref.channel
                            } else {
                                null to 0
                            }
                        }
                    }
                }
            }
        }

        // Track stagger delay per DVR & global active stream index for Hybrid HW+SW allocation
        val perDvrCount = mutableMapOf<String, Int>()
        val isLargeGrid = (mode == GridMode.EIGHT || mode == GridMode.SIXTEEN)
        val staggerStepMs = if (isLargeGrid) 180L else 130L
        var activeStreamIndex = 0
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

                // 9th cell in 8-camera (3x3) layout shows live clock & source summary
                if (mode == GridMode.EIGHT && cellIndex == 8) {
                    val infoTile = LayoutInflater.from(this)
                        .inflate(R.layout.view_info_tile, rowLayout, false)
                    infoTile.layoutParams = cellParams

                    infoClockText = infoTile.findViewById(R.id.tvInfoClock)
                    infoDateText = infoTile.findViewById(R.id.tvInfoDate)
                    val tvHost = infoTile.findViewById<TextView>(R.id.tvInfoDvrHost)
                    tvHost.text = buildInfoTileSubtitle()

                    infoTile.setOnClickListener { showHud() }
                    infoTile.setOnKeyListener { _, keyCode, event ->
                        if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (hasMultiplePagesInGrid()) {
                                navigateNextPageOrChannel()
                                return@setOnKeyListener true
                            }
                        }
                        false
                    }

                    rowLayout.addView(infoTile)
                    startInfoClock()
                } else {
                    val slotIdx = cellIndex
                    val (dvr, channelNum) = resolvedSlots.getOrNull(slotIdx) ?: (null to 0)
                    val tile = CameraTileView(this).apply {
                        layoutParams = cellParams
                    }

                    val rowIndex = r
                    val colIndex = c

                    tile.focusTarget.setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus) {
                            lastFocusedSlotIndex = slotIdx
                        }
                    }

                    tile.setOnTileClickListener { clickedTile ->
                        if (isSingle) {
                            toggleHud()
                        } else {
                            openFullscreenFromTile(clickedTile)
                        }
                    }

                    tile.setOnTileKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnTileKeyListener false

                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (rowIndex == 0) {
                                    showHud()
                                    return@setOnTileKeyListener true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (isSingle) {
                                    navigatePreviousPageOrChannel()
                                    return@setOnTileKeyListener true
                                } else if (colIndex == 0 && hasMultiplePagesInGrid()) {
                                    navigatePreviousPageOrChannel()
                                    return@setOnTileKeyListener true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (isSingle) {
                                    navigateNextPageOrChannel()
                                    return@setOnTileKeyListener true
                                } else if (colIndex == cols - 1 && hasMultiplePagesInGrid()) {
                                    navigateNextPageOrChannel()
                                    return@setOnTileKeyListener true
                                }
                            }
                        }
                        false
                    }

                    rowLayout.addView(tile)
                    activeTiles.add(tile)

                    if (dvr != null && channelNum > 0) {
                        val enableAudio = isSingle && fullscreenAudioOn
                        val dvrIdx = perDvrCount[dvr.id] ?: 0
                        perDvrCount[dvr.id] = dvrIdx + 1
                        val staggerMs = dvrIdx * staggerStepMs
                        val useHw = decoderMode.useHardwareDecoder(mode, activeStreamIndex)
                        activeStreamIndex++
                        val prefix = if (showDvrPrefix) dvr.shortTag(appState.dvrIndexOneBased(dvr.id)) else null
                        val title = ChannelTitlesCache.get(dvr.id, channelNum)

                        tile.startStream(
                            slotIdx = slotIdx,
                            dvr = dvr,
                            channelNumber = channelNum,
                            labelPrefix = prefix,
                            title = title,
                            mainStream = useMain,
                            audioEnabled = enableAudio,
                            fillScreen = fillScreen,
                            useHardwareDecoder = useHw,
                            isLargeGrid = isLargeGrid,
                            startDelayMs = staggerMs
                        )
                    } else {
                        val msg = if (activeSourceType == ActiveSourceType.CUSTOM) {
                            "Vacío • Editá la vista para asignar"
                        } else {
                            getString(R.string.status_inactive_channel)
                        }
                        tile.showInactive(slotIdx, channelNum, msg)
                    }
                }
                cellIndex++
            }
            binding.gridContainer.addView(rowLayout)
        }

        updateHudState()
        restoreFocusToGrid()
    }

    private fun buildInfoTileSubtitle(): String {
        return when (activeSourceType) {
            ActiveSourceType.DVR -> {
                val dvr = currentDvr() ?: return "DVR"
                val pages = totalPagesForDvr(dvr, currentDvrGridMode)
                val suffix = if (pages > 1) " • Pág ${currentPage + 1}/$pages" else ""
                "${dvr.name} (${dvr.host})$suffix"
            }
            ActiveSourceType.CUSTOM -> {
                val view = currentCustomView()
                "Vista: ${view?.name ?: "Personalizada"}"
            }
        }
    }

    private fun hasMultiplePagesInGrid(): Boolean {
        if (activeSourceType != ActiveSourceType.DVR) return false
        val dvr = currentDvr() ?: return false
        return totalPagesForDvr(dvr, currentDvrGridMode) > 1
    }

    private fun startInfoClock() {
        clockJob?.cancel()
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val dateFmt = SimpleDateFormat("EEE dd MMM yyyy", Locale.forLanguageTag("es-AR"))
        clockJob = uiScope.launch {
            while (isActive) {
                val now = Date()
                infoClockText?.text = timeFmt.format(now)
                infoDateText?.text = dateFmt.format(now).replaceFirstChar { it.uppercase() }
                delay(1000L)
            }
        }
    }

    private fun stopAllTiles() {
        activeTiles.forEach { it.stopAndRelease() }
        activeTiles.clear()
    }

    private fun restoreFocusToGrid() {
        if (binding.hudBar.visibility == View.VISIBLE) return
        val target = activeTiles.getOrNull(lastFocusedSlotIndex) ?: activeTiles.firstOrNull()
        target?.post { target.requestTileFocus() }
    }

    private fun isHudVisible(): Boolean = binding.hudBar.visibility == View.VISIBLE

    private fun toggleHud() {
        if (isHudVisible()) hideHud() else showHud()
    }

    private fun showHud() {
        binding.gridContainer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        updateHudState()
        binding.hudBar.visibility = View.VISIBLE

        val focusButton = if (activeSourceType == ActiveSourceType.CUSTOM) {
            binding.btnSource
        } else {
            when (currentDvrGridMode) {
                GridMode.SINGLE -> binding.btnGrid1
                GridMode.QUAD -> binding.btnGrid4
                GridMode.EIGHT -> binding.btnGrid8
                GridMode.SIXTEEN -> binding.btnGrid16
            }
        }
        focusButton.post { focusButton.requestFocus() }
    }

    private fun hideHud() {
        binding.hudBar.visibility = View.GONE
        binding.gridContainer.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        restoreFocusToGrid()
    }

    private fun updateHudState() {
        val isCustom = activeSourceType == ActiveSourceType.CUSTOM
        val isSingle = isSingleCameraFullscreen()

        // Source switcher button label
        binding.btnSource.text = if (isCustom) {
            "⊞ ${currentSourceTitle()} ▾"
        } else {
            "📺 ${currentSourceTitle()} ▾"
        }
        binding.btnSource.isSelected = true

        // Edit button shown only in Custom View mode
        binding.btnEditCustomView.visibility = if (isCustom) View.VISIBLE else View.GONE

        // Grid 1/4/8/16 buttons shown only in DVR mode
        val dvrGridVis = if (isCustom) View.GONE else View.VISIBLE
        binding.btnGrid1.visibility = dvrGridVis
        binding.btnGrid4.visibility = dvrGridVis
        binding.btnGrid8.visibility = dvrGridVis
        binding.btnGrid16.visibility = dvrGridVis

        if (!isCustom) {
            binding.btnGrid1.isSelected = currentDvrGridMode == GridMode.SINGLE
            binding.btnGrid4.isSelected = currentDvrGridMode == GridMode.QUAD
            binding.btnGrid8.isSelected = currentDvrGridMode == GridMode.EIGHT
            binding.btnGrid16.isSelected = currentDvrGridMode == GridMode.SIXTEEN
        }

        // Prev / Next arrows shown when in fullscreen OR when DVR grid has >1 page
        val showPaging = isSingle || hasMultiplePagesInGrid()
        binding.btnPrevPage.visibility = if (showPaging) View.VISIBLE else View.GONE
        binding.btnNextPage.visibility = if (showPaging) View.VISIBLE else View.GONE

        // Aspect ratio toggle
        binding.btnAspect.text = getString(
            if (fillScreen) R.string.hud_aspect_fill else R.string.hud_aspect_original
        )
        binding.btnAspect.isSelected = fillScreen

        // Quality toggle
        binding.btnQuality.text = when (qualityMode) {
            StreamQualityMode.AUTO -> getString(R.string.hud_quality_auto)
            StreamQualityMode.HD -> getString(R.string.hud_quality_hd)
            StreamQualityMode.SD -> getString(R.string.hud_quality_sd)
        }
        binding.btnQuality.isSelected = qualityMode != StreamQualityMode.SD

        // Audio toggle (fullscreen only)
        binding.btnAudio.visibility = if (isSingle) View.VISIBLE else View.GONE
        binding.btnAudio.text = getString(
            if (fullscreenAudioOn) R.string.hud_audio_on else R.string.hud_audio_off
        )
        binding.btnAudio.isSelected = fullscreenAudioOn

        // Update badge
        val upd = availableUpdate
        if (upd != null) {
            binding.btnUpdate.visibility = View.VISIBLE
            binding.btnUpdate.text = "⬆ v${upd.versionName}"
        } else {
            binding.btnUpdate.visibility = View.GONE
        }

        // Subtitle status line
        binding.tvHudSubtitle.text = buildHudSubtitle()

        wireHudFocusChain()
    }

    private fun buildHudSubtitle(): String {
        return when (activeSourceType) {
            ActiveSourceType.DVR -> {
                val dvr = currentDvr() ?: return "Sin DVR"
                if (currentDvrGridMode == GridMode.SINGLE) {
                    val title = ChannelTitlesCache.get(dvr.id, currentSingleChannel)?.let { " • $it" }.orEmpty()
                    "${dvr.name} (${dvr.host}) • Cám $currentSingleChannel/${dvr.totalChannels}$title"
                } else {
                    val pages = totalPagesForDvr(dvr, currentDvrGridMode)
                    val startCh = currentPage * currentDvrGridMode.cameraCount + 1
                    val endCh = (startCh + currentDvrGridMode.cameraCount - 1).coerceAtMost(dvr.totalChannels)
                    "${dvr.name} (${dvr.host}) • Canales $startCh–$endCh (Pág ${currentPage + 1}/$pages)"
                }
            }
            ActiveSourceType.CUSTOM -> {
                val view = currentCustomView() ?: return "Vista"
                val zoomed = customViewZoomedSlot
                if (zoomed != null) {
                    val dvr = appState.findDvr(zoomed.dvrId)
                    val title = ChannelTitlesCache.get(zoomed.dvrId, zoomed.channel)?.let { " • $it" }.orEmpty()
                    "${view.name} • ${dvr?.name ?: "DVR"} CH ${zoomed.channel}$title"
                } else {
                    val validIds = appState.dvrs.map { it.id }.toSet()
                    "Vista personalizada • ${view.name} (${view.activeCameraCount(validIds)}/${view.gridMode.cameraCount} cám)"
                }
            }
        }
    }

    private fun navigateNextPageOrChannel() {
        if (activeSourceType == ActiveSourceType.CUSTOM) {
            val zoomed = customViewZoomedSlot ?: return
            val validSlots = currentCustomView()?.normalizedSlots().orEmpty()
                .filterNotNull()
                .filter { appState.findDvr(it.dvrId) != null }
            if (validSlots.size <= 1) return
            val idx = validSlots.indexOfFirst { it == zoomed }.coerceAtLeast(0)
            val next = validSlots[(idx + 1) % validSlots.size]
            customViewZoomedSlot = next
            rebuildGridAndStartStreams()
            val dvr = appState.findDvr(next.dvrId)
            val title = ChannelTitlesCache.get(next.dvrId, next.channel)?.let { " • $it" }.orEmpty()
            showFloatingHint("${dvr?.name ?: "DVR"} CH ${next.channel}$title", 2000L)
            return
        }

        val dvr = currentDvr() ?: return
        if (currentDvrGridMode == GridMode.SINGLE) {
            currentSingleChannel = if (currentSingleChannel >= dvr.totalChannels) 1 else currentSingleChannel + 1
            repository.saveLastChannel(currentSingleChannel)
            rebuildGridAndStartStreams()
            val title = ChannelTitlesCache.get(dvr.id, currentSingleChannel)?.let { " • $it" }.orEmpty()
            showFloatingHint("${dvr.name} • Cámara $currentSingleChannel/${dvr.totalChannels}$title", 2000L)
        } else {
            val total = totalPagesForDvr(dvr, currentDvrGridMode)
            if (total > 1) {
                currentPage = (currentPage + 1) % total
                rebuildGridAndStartStreams()
                showFloatingHint("${dvr.name} • Página ${currentPage + 1} de $total", 2000L)
            }
        }
    }

    private fun navigatePreviousPageOrChannel() {
        if (activeSourceType == ActiveSourceType.CUSTOM) {
            val zoomed = customViewZoomedSlot ?: return
            val validSlots = currentCustomView()?.normalizedSlots().orEmpty()
                .filterNotNull()
                .filter { appState.findDvr(it.dvrId) != null }
            if (validSlots.size <= 1) return
            val idx = validSlots.indexOfFirst { it == zoomed }.coerceAtLeast(0)
            val prev = validSlots[(idx - 1 + validSlots.size) % validSlots.size]
            customViewZoomedSlot = prev
            rebuildGridAndStartStreams()
            val dvr = appState.findDvr(prev.dvrId)
            val title = ChannelTitlesCache.get(prev.dvrId, prev.channel)?.let { " • $it" }.orEmpty()
            showFloatingHint("${dvr?.name ?: "DVR"} CH ${prev.channel}$title", 2000L)
            return
        }

        val dvr = currentDvr() ?: return
        if (currentDvrGridMode == GridMode.SINGLE) {
            currentSingleChannel = if (currentSingleChannel <= 1) dvr.totalChannels else currentSingleChannel - 1
            repository.saveLastChannel(currentSingleChannel)
            rebuildGridAndStartStreams()
            val title = ChannelTitlesCache.get(dvr.id, currentSingleChannel)?.let { " • $it" }.orEmpty()
            showFloatingHint("${dvr.name} • Cámara $currentSingleChannel/${dvr.totalChannels}$title", 2000L)
        } else {
            val total = totalPagesForDvr(dvr, currentDvrGridMode)
            if (total > 1) {
                currentPage = if (currentPage <= 0) total - 1 else currentPage - 1
                rebuildGridAndStartStreams()
                showFloatingHint("${dvr.name} • Página ${currentPage + 1} de $total", 2000L)
            }
        }
    }

    private fun showFloatingHint(message: String, durationMs: Long) {
        hintJob?.cancel()
        binding.tvFloatingHint.text = message
        binding.tvFloatingHint.visibility = View.VISIBLE
        hintJob = uiScope.launch {
            delay(durationMs)
            binding.tvFloatingHint.visibility = View.GONE
        }
    }

    private fun handleBackNavigation() {
        if (isHudVisible()) {
            hideHud()
            return
        }
        if (activeSourceType == ActiveSourceType.CUSTOM && customViewZoomedSlot != null) {
            customViewZoomedSlot = null
            rebuildGridAndStartStreams()
            return
        }
        val returnGrid = previousDvrGridMode
        if (activeSourceType == ActiveSourceType.DVR && currentDvrGridMode == GridMode.SINGLE && returnGrid != null) {
            previousDvrGridMode = null
            switchDvrGridMode(returnGrid, preferredChannel = currentSingleChannel)
            return
        }
        showHud()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_INFO -> {
                toggleHud()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                handleBackNavigation()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_PAGE_UP -> {
                navigateNextPageOrChannel()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                navigatePreviousPageOrChannel()
                return true
            }
            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                val number = keyCode - KeyEvent.KEYCODE_0
                if (activeSourceType == ActiveSourceType.DVR) {
                    val dvr = currentDvr()
                    if (dvr != null && number <= dvr.totalChannels) {
                        if (currentDvrGridMode != GridMode.SINGLE) {
                            previousDvrGridMode = currentDvrGridMode
                        }
                        currentDvrGridMode = GridMode.SINGLE
                        currentSingleChannel = number
                        repository.saveLastChannel(number)
                        hideHud()
                        rebuildGridAndStartStreams()
                        return true
                    }
                } else {
                    val tile = activeTiles.getOrNull(number - 1)
                    if (tile != null && tile.isActiveCamera) {
                        openFullscreenFromTile(tile)
                        return true
                    }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

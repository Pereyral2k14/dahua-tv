package com.dahuatv.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.DvrConfig
import com.dahuatv.viewer.databinding.ActivityMainBinding
import com.dahuatv.viewer.network.DahuaLanClient
import com.dahuatv.viewer.player.CameraTileView
import com.dahuatv.viewer.player.VlcEngine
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
    private var config: DvrConfig = DvrConfig()

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null
    private var hintJob: Job? = null
    private var titlesJob: Job? = null

    private var currentGridMode: GridMode = GridMode.QUAD
    private var previousGridMode: GridMode? = null
    private var currentPage: Int = 0
    private var currentSingleChannel: Int = 1
    private var fullscreenAudioOn: Boolean = true
    private var fullscreenMainStream: Boolean = true

    private val activeTiles = mutableListOf<CameraTileView>()
    private var infoClockText: TextView? = null
    private var infoDateText: TextView? = null
    private var lastFocusedChannel: Int = 1
    private var channelTitles: Map<Int, String> = emptyMap()
    private var launchedSettingsAutomatically = false
    private var justSavedSettings = false

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val updated = repository.loadConfig()
        if (!updated.isConfigured) {
            finish()
            return@registerForActivityResult
        }
        config = updated
        if (result.resultCode == RESULT_OK) {
            currentGridMode = config.defaultGrid
            previousGridMode = null
            currentPage = 0
            fullscreenAudioOn = config.audioInFullscreen
            fullscreenMainStream = config.mainStreamInFullscreen
            justSavedSettings = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        config = repository.loadConfig()
        currentGridMode = config.defaultGrid
        currentSingleChannel = repository.loadLastChannel().coerceIn(1, config.totalChannels)
        lastFocusedChannel = currentSingleChannel
        fullscreenAudioOn = config.audioInFullscreen
        fullscreenMainStream = config.mainStreamInFullscreen

        setupHudControls()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        })

        if (!config.isConfigured) {
            launchedSettingsAutomatically = true
            openSettings(firstSetup = true)
        }
    }

    override fun onStart() {
        super.onStart()
        config = repository.loadConfig()
        if (!config.isConfigured) {
            if (!launchedSettingsAutomatically) {
                launchedSettingsAutomatically = true
                openSettings(firstSetup = true)
            }
            return
        }
        launchedSettingsAutomatically = false
        fullscreenAudioOn = config.audioInFullscreen
        fullscreenMainStream = config.mainStreamInFullscreen
        loadChannelTitlesAsync()
        rebuildGridAndStartStreams()
        if (justSavedSettings) {
            justSavedSettings = false
            showFloatingHint("Conectado a ${config.host} • Atrás o Arriba: abrir menú", 4200L)
        } else {
            showFloatingHint("OK: ampliar cámara • Menú / Atrás: cambiar vista 1 / 4 / 8 / 16", 4200L)
        }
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

    private fun setupHudControls() {
        binding.btnGrid1.setOnClickListener {
            previousGridMode = null
            switchGridMode(GridMode.SINGLE, preferredChannel = lastFocusedChannel)
            hideHud()
        }
        binding.btnGrid4.setOnClickListener {
            previousGridMode = null
            switchGridMode(GridMode.QUAD)
            hideHud()
        }
        binding.btnGrid8.setOnClickListener {
            previousGridMode = null
            switchGridMode(GridMode.EIGHT)
            hideHud()
        }
        binding.btnGrid16.setOnClickListener {
            previousGridMode = null
            switchGridMode(GridMode.SIXTEEN)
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

        binding.btnQuality.setOnClickListener {
            fullscreenMainStream = !fullscreenMainStream
            repository.saveMainStreamInFullscreen(fullscreenMainStream)
            updateHudState()
            if (currentGridMode == GridMode.SINGLE) {
                rebuildGridAndStartStreams()
                showFloatingHint(
                    if (fullscreenMainStream) "Calidad HD (Main-stream)" else "Calidad SD (Sub-stream)",
                    2200L
                )
            }
        }

        binding.btnAudio.setOnClickListener {
            fullscreenAudioOn = !fullscreenAudioOn
            repository.saveAudioInFullscreen(fullscreenAudioOn)
            updateHudState()
            if (currentGridMode == GridMode.SINGLE) {
                // Rebuild single stream so :no-audio option is added/removed cleanly
                rebuildGridAndStartStreams()
                showFloatingHint(
                    if (fullscreenAudioOn) "Audio activado" else "Audio silenciado",
                    2000L
                )
            }
        }

        binding.btnReconnect.setOnClickListener {
            activeTiles.forEach { it.reconnectNow() }
            hideHud()
            showFloatingHint("Reconectando cámaras…", 2200L)
        }

        binding.btnSettings.setOnClickListener {
            hideHud()
            openSettings(firstSetup = false)
        }

        binding.btnExit.setOnClickListener {
            finish()
        }

        // Pressing DOWN on any HUD button returns cleanly to the camera grid
        val hudButtons = listOf(
            binding.btnGrid1, binding.btnGrid4, binding.btnGrid8, binding.btnGrid16,
            binding.btnPrevPage, binding.btnNextPage, binding.btnQuality, binding.btnAudio,
            binding.btnReconnect, binding.btnSettings, binding.btnExit
        )
        hudButtons.forEach { btn ->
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

    private fun openSettings(firstSetup: Boolean) {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            putExtra(SettingsActivity.EXTRA_FIRST_SETUP, firstSetup)
        }
        settingsLauncher.launch(intent)
    }

    private fun loadChannelTitlesAsync() {
        titlesJob?.cancel()
        titlesJob = uiScope.launch {
            val titles = DahuaLanClient.fetchChannelTitles(config)
            if (titles.isNotEmpty()) {
                channelTitles = titles
                activeTiles.forEach { tile ->
                    val isMain = currentGridMode == GridMode.SINGLE && fullscreenMainStream
                    tile.updateLabel(tile.channel, channelTitles[tile.channel], isMain)
                }
            }
        }
    }

    private fun switchGridMode(newMode: GridMode, preferredChannel: Int? = null) {
        currentGridMode = newMode
        repository.saveLastGridMode(newMode)

        if (newMode == GridMode.SINGLE) {
            val ch = (preferredChannel ?: currentSingleChannel).coerceIn(1, config.totalChannels)
            currentSingleChannel = ch
            lastFocusedChannel = ch
            repository.saveLastChannel(ch)
        } else {
            val maxPage = (totalPagesFor(newMode) - 1).coerceAtLeast(0)
            if (preferredChannel != null) {
                currentPage = ((preferredChannel - 1) / newMode.cameraCount).coerceIn(0, maxPage)
            } else {
                currentPage = currentPage.coerceIn(0, maxPage)
            }
        }

        rebuildGridAndStartStreams()
    }

    private fun openSingleCameraFromGrid(channel: Int) {
        if (channel > config.totalChannels) {
            showFloatingHint("Canal $channel no configurado (ver Ajustes)", 2200L)
            return
        }
        previousGridMode = currentGridMode
        currentGridMode = GridMode.SINGLE
        currentSingleChannel = channel
        lastFocusedChannel = channel
        repository.saveLastChannel(channel)
        hideHud()
        rebuildGridAndStartStreams()
        val label = channelTitles[channel]?.let { "CH $channel • $it" } ?: "Cámara $channel"
        showFloatingHint("$label • ◀ ▶ cambiar cámara • Atrás volver", 3000L)
    }

    private fun totalPagesFor(mode: GridMode): Int {
        if (mode == GridMode.SINGLE) return config.totalChannels.coerceAtLeast(1)
        return ((config.totalChannels + mode.cameraCount - 1) / mode.cameraCount).coerceAtLeast(1)
    }

    private fun rebuildGridAndStartStreams() {
        stopAllTiles()
        clockJob?.cancel()
        infoClockText = null
        infoDateText = null
        binding.gridContainer.removeAllViews()

        val mode = currentGridMode
        val rows = mode.rows
        val cols = mode.columns
        val marginPx = (2 * resources.displayMetrics.density).toInt()

        val channelsToDisplay: List<Int> = if (mode == GridMode.SINGLE) {
            listOf(currentSingleChannel.coerceIn(1, config.totalChannels))
        } else {
            val startChannel = currentPage * mode.cameraCount + 1
            (0 until mode.cameraCount).map { startChannel + it }
        }

        var cellIndex = 0
        var streamStartIndex = 0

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

                // In 8-camera mode (3x3), the 9th cell (row 2, col 2) shows a sleek live clock & DVR info tile
                if (mode == GridMode.EIGHT && cellIndex == 8) {
                    val infoTile = LayoutInflater.from(this)
                        .inflate(R.layout.view_info_tile, rowLayout, false)
                    infoTile.layoutParams = cellParams

                    infoClockText = infoTile.findViewById(R.id.tvInfoClock)
                    infoDateText = infoTile.findViewById(R.id.tvInfoDate)
                    val tvHost = infoTile.findViewById<TextView>(R.id.tvInfoDvrHost)
                    val pageSuffix = if (totalPagesFor(mode) > 1) {
                        " • Pág ${currentPage + 1}/${totalPagesFor(mode)}"
                    } else {
                        ""
                    }
                    tvHost.text = "DVR ${config.host}$pageSuffix"

                    infoTile.setOnClickListener { showHud() }
                    infoTile.setOnKeyListener { _, keyCode, event ->
                        if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (totalPagesFor(mode) > 1) {
                                navigateNextPageOrChannel()
                                return@setOnKeyListener true
                            }
                        }
                        false
                    }

                    rowLayout.addView(infoTile)
                    startInfoClock()
                } else {
                    val channelNumber = channelsToDisplay[cellIndex]
                    val tile = CameraTileView(this).apply {
                        layoutParams = cellParams
                    }

                    val rowIndex = r
                    val colIndex = c

                    tile.focusTarget.setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus) {
                            lastFocusedChannel = channelNumber
                        }
                    }

                    tile.setOnTileClickListener { clickedChannel ->
                        if (currentGridMode == GridMode.SINGLE) {
                            toggleHud()
                        } else {
                            openSingleCameraFromGrid(clickedChannel)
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
                                if (currentGridMode == GridMode.SINGLE) {
                                    navigatePreviousPageOrChannel()
                                    return@setOnTileKeyListener true
                                } else if (colIndex == 0 && totalPagesFor(currentGridMode) > 1) {
                                    navigatePreviousPageOrChannel()
                                    return@setOnTileKeyListener true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (currentGridMode == GridMode.SINGLE) {
                                    navigateNextPageOrChannel()
                                    return@setOnTileKeyListener true
                                } else if (colIndex == cols - 1 && totalPagesFor(currentGridMode) > 1) {
                                    navigateNextPageOrChannel()
                                    return@setOnTileKeyListener true
                                }
                            }
                        }
                        false
                    }

                    rowLayout.addView(tile)
                    activeTiles.add(tile)

                    if (channelNumber <= config.totalChannels) {
                        val useMain = (mode == GridMode.SINGLE) && fullscreenMainStream
                        val enableAudio = (mode == GridMode.SINGLE) && fullscreenAudioOn
                        val staggerMs = streamStartIndex * 130L
                        streamStartIndex++
                        tile.startStream(
                            config = config,
                            channelNumber = channelNumber,
                            title = channelTitles[channelNumber],
                            mainStream = useMain,
                            audioEnabled = enableAudio,
                            startDelayMs = staggerMs
                        )
                    } else {
                        tile.showInactive(channelNumber)
                    }
                }
                cellIndex++
            }
            binding.gridContainer.addView(rowLayout)
        }

        updateHudState()
        restoreFocusToGrid()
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
        val target = activeTiles.firstOrNull { it.channel == lastFocusedChannel }
            ?: activeTiles.firstOrNull()
        target?.post { target.requestTileFocus() }
    }

    private fun isHudVisible(): Boolean = binding.hudBar.visibility == View.VISIBLE

    private fun toggleHud() {
        if (isHudVisible()) hideHud() else showHud()
    }

    private fun showHud() {
        updateHudState()
        binding.hudBar.visibility = View.VISIBLE
        val focusButton = when (currentGridMode) {
            GridMode.SINGLE -> binding.btnGrid1
            GridMode.QUAD -> binding.btnGrid4
            GridMode.EIGHT -> binding.btnGrid8
            GridMode.SIXTEEN -> binding.btnGrid16
        }
        focusButton.post { focusButton.requestFocus() }
    }

    private fun hideHud() {
        binding.hudBar.visibility = View.GONE
        restoreFocusToGrid()
    }

    private fun updateHudState() {
        setBtnSelected(binding.btnGrid1, currentGridMode == GridMode.SINGLE)
        setBtnSelected(binding.btnGrid4, currentGridMode == GridMode.QUAD)
        setBtnSelected(binding.btnGrid8, currentGridMode == GridMode.EIGHT)
        setBtnSelected(binding.btnGrid16, currentGridMode == GridMode.SIXTEEN)

        val isSingle = currentGridMode == GridMode.SINGLE
        val totalPages = totalPagesFor(currentGridMode)
        val showPaging = isSingle || totalPages > 1

        binding.btnPrevPage.visibility = if (showPaging) View.VISIBLE else View.GONE
        binding.btnNextPage.visibility = if (showPaging) View.VISIBLE else View.GONE
        binding.btnPrevPage.text = if (isSingle) "◀ Cám" else getString(R.string.hud_prev_page)
        binding.btnNextPage.text = if (isSingle) "Cám ▶" else getString(R.string.hud_next_page)

        binding.btnQuality.visibility = if (isSingle) View.VISIBLE else View.GONE
        binding.btnQuality.text = getString(
            if (fullscreenMainStream) R.string.hud_quality_hd else R.string.hud_quality_sd
        )
        binding.btnQuality.isSelected = fullscreenMainStream

        binding.btnAudio.visibility = if (isSingle) View.VISIBLE else View.GONE
        binding.btnAudio.text = getString(
            if (fullscreenAudioOn) R.string.hud_audio_on else R.string.hud_audio_off
        )
        binding.btnAudio.isSelected = fullscreenAudioOn

        binding.tvHudSubtitle.text = if (isSingle) {
            val chName = channelTitles[currentSingleChannel]?.let { " • $it" }.orEmpty()
            "${config.host} • Cám $currentSingleChannel/${config.totalChannels}$chName"
        } else {
            val startCh = currentPage * currentGridMode.cameraCount + 1
            val endCh = (startCh + currentGridMode.cameraCount - 1).coerceAtMost(config.totalChannels)
            "${config.host} • Canales $startCh–$endCh (Pág ${currentPage + 1}/$totalPages)"
        }
    }

    private fun setBtnSelected(btn: Button, selected: Boolean) {
        btn.isSelected = selected
    }

    private fun navigateNextPageOrChannel() {
        if (currentGridMode == GridMode.SINGLE) {
            currentSingleChannel = if (currentSingleChannel >= config.totalChannels) 1 else currentSingleChannel + 1
            lastFocusedChannel = currentSingleChannel
            repository.saveLastChannel(currentSingleChannel)
            rebuildGridAndStartStreams()
            val title = channelTitles[currentSingleChannel]?.let { " • $it" }.orEmpty()
            showFloatingHint("Cámara $currentSingleChannel/${config.totalChannels}$title", 2000L)
        } else {
            val total = totalPagesFor(currentGridMode)
            if (total > 1) {
                currentPage = (currentPage + 1) % total
                rebuildGridAndStartStreams()
                showFloatingHint("Página ${currentPage + 1} de $total", 2000L)
            }
        }
    }

    private fun navigatePreviousPageOrChannel() {
        if (currentGridMode == GridMode.SINGLE) {
            currentSingleChannel = if (currentSingleChannel <= 1) config.totalChannels else currentSingleChannel - 1
            lastFocusedChannel = currentSingleChannel
            repository.saveLastChannel(currentSingleChannel)
            rebuildGridAndStartStreams()
            val title = channelTitles[currentSingleChannel]?.let { " • $it" }.orEmpty()
            showFloatingHint("Cámara $currentSingleChannel/${config.totalChannels}$title", 2000L)
        } else {
            val total = totalPagesFor(currentGridMode)
            if (total > 1) {
                currentPage = if (currentPage <= 0) total - 1 else currentPage - 1
                rebuildGridAndStartStreams()
                showFloatingHint("Página ${currentPage + 1} de $total", 2000L)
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
        val returnGrid = previousGridMode
        if (currentGridMode == GridMode.SINGLE && returnGrid != null) {
            previousGridMode = null
            switchGridMode(returnGrid, preferredChannel = currentSingleChannel)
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
                if (number <= config.totalChannels) {
                    if (currentGridMode != GridMode.SINGLE) {
                        previousGridMode = currentGridMode
                    }
                    openSingleCameraFromGrid(number)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

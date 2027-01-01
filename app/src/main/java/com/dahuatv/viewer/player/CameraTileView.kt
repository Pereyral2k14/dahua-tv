package com.dahuatv.viewer.player

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.DvrDevice
import com.dahuatv.viewer.databinding.ViewCameraTileBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

class CameraTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding: ViewCameraTileBinding =
        ViewCameraTileBinding.inflate(LayoutInflater.from(context), this, true)

    private var tileScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startJob: Job? = null
    private var retryJob: Job? = null
    private var watchdogJob: Job? = null

    private var mediaPlayer: MediaPlayer? = null
    private var currentDvr: DvrDevice? = null
    private var currentLabelPrefix: String? = null
    private var currentTitle: String? = null
    private var currentMainStream: Boolean = false
    private var currentAudioEnabled: Boolean = false
    private var currentFillScreen: Boolean = true
    private var currentUseHwDecoder: Boolean = true
    private var currentIsLargeGrid: Boolean = false
    private var retryAttempt: Int = 0
    private var isPlayingVideo: Boolean = false

    var dvrId: String = ""
        private set
    var channel: Int = 1
        private set
    var slotIndex: Int = 0
        private set
    var isActiveCamera: Boolean = false
        private set

    val focusTarget: View
        get() = binding.tileRoot

    init {
        isFocusable = false
        isClickable = false

        binding.textureView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0 && (w != (oldRight - oldLeft) || h != (oldBottom - oldTop))) {
                applyVideoScaling(w, h)
            }
        }
    }

    fun setOnTileClickListener(listener: (CameraTileView) -> Unit) {
        binding.tileRoot.setOnClickListener { listener(this) }
    }

    fun setOnTileKeyListener(listener: (View, Int, KeyEvent) -> Boolean) {
        binding.tileRoot.setOnKeyListener { view, keyCode, event ->
            listener(view, keyCode, event)
        }
    }

    fun requestTileFocus(): Boolean = binding.tileRoot.requestFocus()

    fun updateLabel(labelPrefix: String?, channelNumber: Int, title: String?, mainStream: Boolean) {
        channel = channelNumber
        currentLabelPrefix = labelPrefix
        currentTitle = title
        val base = if (!labelPrefix.isNullOrBlank()) {
            "$labelPrefix·CH $channelNumber"
        } else {
            "CH $channelNumber"
        }
        binding.tvChannelLabel.text = if (!title.isNullOrBlank()) "$base • $title" else base
        binding.tvStreamBadge.text = if (mainStream) "HD" else "SD"
    }

    fun showInactive(
        slotIdx: Int,
        channelNumber: Int,
        message: String = context.getString(R.string.status_inactive_channel)
    ) {
        stopAndRelease(keepUi = true)
        slotIndex = slotIdx
        dvrId = ""
        channel = channelNumber
        isActiveCamera = false
        binding.tvChannelLabel.text = if (channelNumber > 0) "CH $channelNumber" else "Pos ${slotIdx + 1}"
        binding.tvStreamBadge.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        binding.tvStatusMessage.text = message
        binding.statusOverlay.visibility = View.VISIBLE
        setStatusDotColor(R.color.text_muted)
    }

    fun startStream(
        slotIdx: Int,
        dvr: DvrDevice,
        channelNumber: Int,
        labelPrefix: String?,
        title: String?,
        mainStream: Boolean,
        audioEnabled: Boolean,
        fillScreen: Boolean,
        useHardwareDecoder: Boolean = true,
        isLargeGrid: Boolean = false,
        startDelayMs: Long = 0L
    ) {
        stopAndRelease(keepUi = true)
        ensureScope()

        slotIndex = slotIdx
        dvrId = dvr.id
        channel = channelNumber
        isActiveCamera = true
        currentDvr = dvr
        currentLabelPrefix = labelPrefix
        currentTitle = title
        currentMainStream = mainStream
        currentAudioEnabled = audioEnabled
        currentFillScreen = fillScreen
        currentUseHwDecoder = useHardwareDecoder
        currentIsLargeGrid = isLargeGrid
        retryAttempt = 0
        isPlayingVideo = false

        binding.tvStreamBadge.visibility = View.VISIBLE
        updateLabel(labelPrefix, channelNumber, title, mainStream)
        showConnectingState(context.getString(R.string.status_connecting))

        startJob = tileScope.launch {
            if (startDelayMs > 0L) {
                delay(startDelayMs)
            }
            if (!isActive) return@launch
            launchPlayer(dvr, channelNumber, mainStream, audioEnabled, currentUseHwDecoder, isLargeGrid)
        }
    }

    fun setFillScreen(fill: Boolean) {
        currentFillScreen = fill
        applyVideoScaling(binding.textureView.width, binding.textureView.height)
    }

    fun reconnectNow() {
        val dvr = currentDvr ?: return
        if (!isActiveCamera) return
        retryAttempt = 0
        startStream(
            slotIdx = slotIndex,
            dvr = dvr,
            channelNumber = channel,
            labelPrefix = currentLabelPrefix,
            title = currentTitle,
            mainStream = currentMainStream,
            audioEnabled = currentAudioEnabled,
            fillScreen = currentFillScreen,
            useHardwareDecoder = currentUseHwDecoder,
            isLargeGrid = currentIsLargeGrid,
            startDelayMs = 0L
        )
    }

    private fun launchPlayer(
        dvr: DvrDevice,
        channelNumber: Int,
        mainStream: Boolean,
        audioEnabled: Boolean,
        useHardwareDecoder: Boolean,
        isLargeGrid: Boolean
    ) {
        releaseMediaPlayerAsync(mediaPlayer)
        mediaPlayer = null
        isPlayingVideo = false

        val libVlc = VlcEngine.get(context)
        val player = MediaPlayer(libVlc)
        mediaPlayer = player

        val vout = player.vlcVout
        vout.setVideoView(binding.textureView)
        if (binding.textureView.width > 0 && binding.textureView.height > 0) {
            vout.setWindowSize(binding.textureView.width, binding.textureView.height)
        }
        vout.attachViews()

        player.setEventListener { event ->
            if (mediaPlayer !== player) return@setEventListener
            when (event.type) {
                MediaPlayer.Event.Opening,
                MediaPlayer.Event.Buffering -> {
                    if (!isPlayingVideo) {
                        post { showConnectingState(context.getString(R.string.status_connecting)) }
                    }
                }
                MediaPlayer.Event.Vout -> {
                    post {
                        applyVideoScaling(binding.textureView.width, binding.textureView.height)
                    }
                }
                MediaPlayer.Event.Playing -> {
                    isPlayingVideo = true
                    retryAttempt = 0
                    watchdogJob?.cancel()
                    post {
                        binding.statusOverlay.visibility = View.GONE
                        setStatusDotColor(R.color.status_online)
                        applyVideoScaling(binding.textureView.width, binding.textureView.height)
                        runCatching {
                            player.volume = if (currentAudioEnabled) 100 else 0
                        }
                    }
                }
                MediaPlayer.Event.EncounteredError,
                MediaPlayer.Event.EndReached -> {
                    isPlayingVideo = false
                    watchdogJob?.cancel()
                    post { scheduleReconnect() }
                }
            }
        }

        val url = dvr.buildRtspUrl(channel = channelNumber, mainStream = mainStream)
        val media = Media(libVlc, Uri.parse(url)).apply {
            if (useHardwareDecoder) {
                setHWDecoderEnabled(true, false)
            } else {
                // Explicit CPU software decoding (avcodec) — avoids Android TV MediaCodec 4-instance ceiling
                setHWDecoderEnabled(false, false)
                addOption(":avcodec-threads=2")
                addOption(":avcodec-skiploopfilter=4")
                addOption(":avcodec-fast")
            }

            if (dvr.useTcp) {
                addOption(":rtsp-tcp")
            }
            val netCache = when {
                isLargeGrid -> 650
                mainStream -> 450
                else -> 400
            }
            addOption(":network-caching=$netCache")
            addOption(":live-caching=${if (isLargeGrid) 400 else 300}")
            addOption(":clock-jitter=0")
            addOption(":clock-synchro=0")
            if (!audioEnabled) {
                addOption(":no-audio")
            }
        }

        player.media = media
        media.release()
        player.play()

        watchdogJob?.cancel()
        watchdogJob = tileScope.launch {
            delay(14_000L)
            if (isActive && !isPlayingVideo && mediaPlayer === player) {
                scheduleReconnect()
            }
        }
    }

    private fun scheduleReconnect() {
        val dvr = currentDvr ?: return
        retryAttempt++

        // Automatic fallback: if a hardware-decoded tile fails/stalls, switch it to software decoding on retry
        if (currentUseHwDecoder) {
            currentUseHwDecoder = false
        }

        val delaySeconds = when {
            retryAttempt <= 1 -> 3
            retryAttempt == 2 -> 6
            retryAttempt == 3 -> 10
            else -> 15
        }

        binding.progressBar.visibility = View.GONE
        binding.tvStatusMessage.text = "Sin señal • Reintento en ${delaySeconds}s"
        binding.statusOverlay.visibility = View.VISIBLE
        setStatusDotColor(R.color.status_error)

        retryJob?.cancel()
        retryJob = tileScope.launch {
            delay(delaySeconds * 1000L)
            if (!isActive) return@launch
            showConnectingState(context.getString(R.string.status_connecting))
            launchPlayer(dvr, channel, currentMainStream, currentAudioEnabled, currentUseHwDecoder, currentIsLargeGrid)
        }
    }

    private fun showConnectingState(message: String) {
        binding.progressBar.visibility = View.VISIBLE
        binding.tvStatusMessage.text = message
        binding.statusOverlay.visibility = View.VISIBLE
        setStatusDotColor(R.color.status_connecting)
    }

    private fun setStatusDotColor(colorRes: Int) {
        val bg = binding.statusDot.background?.mutate() as? GradientDrawable
        bg?.setColor(ContextCompat.getColor(context, colorRes))
    }

    private fun applyVideoScaling(width: Int, height: Int) {
        val player = mediaPlayer ?: return
        if (width <= 0 || height <= 0) return
        runCatching {
            if (player.vlcVout.areViewsAttached()) {
                player.vlcVout.setWindowSize(width, height)
            }
            player.aspectRatio = if (currentFillScreen) "$width:$height" else null
            player.scale = 0f
        }
    }

    fun stopAndRelease(keepUi: Boolean = false) {
        startJob?.cancel()
        retryJob?.cancel()
        watchdogJob?.cancel()
        startJob = null
        retryJob = null
        watchdogJob = null
        isPlayingVideo = false

        val playerToRelease = mediaPlayer
        mediaPlayer = null
        releaseMediaPlayerAsync(playerToRelease)

        if (!keepUi) {
            currentDvr = null
            isActiveCamera = false
        }
    }

    private fun releaseMediaPlayerAsync(player: MediaPlayer?) {
        if (player == null) return
        runCatching {
            player.setEventListener(null)
            if (player.vlcVout.areViewsAttached()) {
                player.vlcVout.detachViews()
            }
        }
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }

    private fun ensureScope() {
        if (!tileScope.isActive) {
            tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAndRelease()
        tileScope.cancel()
    }
}

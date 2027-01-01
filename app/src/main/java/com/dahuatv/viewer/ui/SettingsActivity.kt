package com.dahuatv.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.BuildConfig
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.DecoderMode
import com.dahuatv.viewer.data.StreamQualityMode
import com.dahuatv.viewer.databinding.ActivitySettingsBinding
import com.dahuatv.viewer.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var repository: ConfigRepository

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updateJob: Job? = null

    private var selectedFillScreen: Boolean = true
    private var selectedQualityMode: StreamQualityMode = StreamQualityMode.AUTO
    private var selectedDecoderMode: DecoderMode = DecoderMode.HYBRID

    private val subScreenLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        refreshCounts()
        // If user clicked "Ver" on a DVR or Custom View inside the sub-screen, return immediately to MainActivity
        if (result.resultCode == RESULT_OK) {
            savePreferences()
            setResult(RESULT_OK)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        binding.tvAppVersion.text = "v${BuildConfig.VERSION_NAME}"

        val state = repository.loadAppState()
        selectedFillScreen = state.fillScreen
        selectedQualityMode = state.qualityMode
        selectedDecoderMode = state.decoderMode
        binding.cbAudioFullscreen.isChecked = state.audioInFullscreen
        binding.cbAutoUpdates.isChecked = state.autoCheckUpdates

        refreshCounts()
        updateAspectUi()
        updateQualityUi()
        updateDecoderUi()
        setupListeners()

        binding.btnManageDvrs.requestFocus()
    }

    private fun refreshCounts() {
        val state = repository.loadAppState()
        binding.btnManageDvrs.text = "📹 Administrar DVRs (${state.dvrs.size})"
        binding.btnManageCustomViews.text = "⊞ Vistas personalizadas (${state.customViews.size})"
    }

    private fun setupListeners() {
        binding.btnManageDvrs.setOnClickListener {
            savePreferences()
            subScreenLauncher.launch(Intent(this, DvrManagerActivity::class.java))
        }
        binding.btnManageCustomViews.setOnClickListener {
            savePreferences()
            subScreenLauncher.launch(Intent(this, CustomViewsActivity::class.java))
        }

        binding.btnAspectFill.setOnClickListener { selectedFillScreen = true; updateAspectUi() }
        binding.btnAspectOriginal.setOnClickListener { selectedFillScreen = false; updateAspectUi() }

        binding.btnQualityAuto.setOnClickListener { selectedQualityMode = StreamQualityMode.AUTO; updateQualityUi() }
        binding.btnQualityHd.setOnClickListener { selectedQualityMode = StreamQualityMode.HD; updateQualityUi() }
        binding.btnQualitySd.setOnClickListener { selectedQualityMode = StreamQualityMode.SD; updateQualityUi() }

        binding.btnDecHybrid.setOnClickListener { selectedDecoderMode = DecoderMode.HYBRID; updateDecoderUi() }
        binding.btnDecSwMulti.setOnClickListener { selectedDecoderMode = DecoderMode.SOFTWARE_MULTI; updateDecoderUi() }
        binding.btnDecSwAll.setOnClickListener { selectedDecoderMode = DecoderMode.SOFTWARE_ALL; updateDecoderUi() }

        binding.btnCheckUpdate.setOnClickListener { runManualUpdateCheck() }
        binding.btnSaveConnect.setOnClickListener {
            savePreferences()
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun updateAspectUi() {
        binding.btnAspectFill.isSelected = selectedFillScreen
        binding.btnAspectOriginal.isSelected = !selectedFillScreen
    }

    private fun updateQualityUi() {
        binding.btnQualityAuto.isSelected = selectedQualityMode == StreamQualityMode.AUTO
        binding.btnQualityHd.isSelected = selectedQualityMode == StreamQualityMode.HD
        binding.btnQualitySd.isSelected = selectedQualityMode == StreamQualityMode.SD
    }

    private fun updateDecoderUi() {
        binding.btnDecHybrid.isSelected = selectedDecoderMode == DecoderMode.HYBRID
        binding.btnDecSwMulti.isSelected = selectedDecoderMode == DecoderMode.SOFTWARE_MULTI
        binding.btnDecSwAll.isSelected = selectedDecoderMode == DecoderMode.SOFTWARE_ALL
    }

    private fun savePreferences() {
        repository.saveGlobalPreferences(
            fillScreen = selectedFillScreen,
            qualityMode = selectedQualityMode,
            decoderMode = selectedDecoderMode,
            audioInFullscreen = binding.cbAudioFullscreen.isChecked,
            autoCheckUpdates = binding.cbAutoUpdates.isChecked
        )
    }

    private fun runManualUpdateCheck() {
        updateJob?.cancel()
        binding.btnCheckUpdate.isEnabled = false
        showStatusMessage("Buscando actualizaciones en GitHub…", R.color.status_connecting)

        updateJob = uiScope.launch {
            val result = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            binding.btnCheckUpdate.isEnabled = true
            result.onSuccess { info ->
                if (info != null) {
                    showStatusMessage("⬆ Nueva versión v${info.versionName} disponible.", R.color.accent_cyan)
                    UpdateDialogHelper.showUpdateAvailableDialog(this@SettingsActivity, uiScope, info)
                } else {
                    showStatusMessage("✓ Ya tenés la última versión instalada (v${BuildConfig.VERSION_NAME}).", R.color.status_online)
                }
            }.onFailure {
                showStatusMessage("✕ No se pudo verificar actualizaciones (verificá conexión a internet).", R.color.status_error)
            }
        }
    }

    private fun showStatusMessage(text: String, colorRes: Int) {
        binding.tvTestStatus.visibility = View.VISIBLE
        binding.tvTestStatus.text = text
        binding.tvTestStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }
}

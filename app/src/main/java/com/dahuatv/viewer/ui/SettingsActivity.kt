package com.dahuatv.viewer.ui

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.DvrConfig
import com.dahuatv.viewer.databinding.ActivitySettingsBinding
import com.dahuatv.viewer.network.ConnectionTestResult
import com.dahuatv.viewer.network.DahuaLanClient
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
    private var testJob: Job? = null

    private var selectedChannels: Int = 8
    private var selectedDefaultGrid: GridMode = GridMode.QUAD
    private var passwordVisible: Boolean = false
    private var isFirstSetup: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        isFirstSetup = intent.getBooleanExtra(EXTRA_FIRST_SETUP, false)

        val currentConfig = repository.loadConfig()
        populateForm(currentConfig)
        setupListeners()

        binding.btnCancel.visibility = if (isFirstSetup && !currentConfig.isConfigured) {
            View.GONE
        } else {
            View.VISIBLE
        }

        // Start TV remote focus right on the IP field when empty, or Save button when already configured
        if (currentConfig.host.isBlank()) {
            binding.etHost.requestFocus()
        } else {
            binding.btnSaveConnect.requestFocus()
        }
    }

    private fun populateForm(config: DvrConfig) {
        binding.etHost.setText(config.host)
        binding.etRtspPort.setText(config.rtspPort.toString())
        binding.etHttpPort.setText(config.httpPort.toString())
        binding.etUsername.setText(config.username)
        binding.etPassword.setText(config.password)

        selectedChannels = when {
            config.totalChannels <= 4 -> 4
            config.totalChannels <= 8 -> 8
            else -> 16
        }
        selectedDefaultGrid = config.defaultGrid

        binding.cbAudioFullscreen.isChecked = config.audioInFullscreen
        binding.cbMainStreamFullscreen.isChecked = config.mainStreamInFullscreen
        binding.cbUseTcp.isChecked = config.useTcp

        updateChannelSelectionUi()
        updateDefaultGridUi()
    }

    private fun setupListeners() {
        binding.btnTogglePassword.setOnClickListener {
            passwordVisible = !passwordVisible
            binding.etPassword.inputType = if (passwordVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            binding.etPassword.setSelection(binding.etPassword.text?.length ?: 0)
            binding.btnTogglePassword.text = getString(
                if (passwordVisible) R.string.btn_hide_password else R.string.btn_show_password
            )
        }

        binding.btnCh4.setOnClickListener { selectedChannels = 4; updateChannelSelectionUi() }
        binding.btnCh8.setOnClickListener { selectedChannels = 8; updateChannelSelectionUi() }
        binding.btnCh16.setOnClickListener { selectedChannels = 16; updateChannelSelectionUi() }

        binding.btnDefault1.setOnClickListener { selectedDefaultGrid = GridMode.SINGLE; updateDefaultGridUi() }
        binding.btnDefault4.setOnClickListener { selectedDefaultGrid = GridMode.QUAD; updateDefaultGridUi() }
        binding.btnDefault8.setOnClickListener { selectedDefaultGrid = GridMode.EIGHT; updateDefaultGridUi() }
        binding.btnDefault16.setOnClickListener { selectedDefaultGrid = GridMode.SIXTEEN; updateDefaultGridUi() }

        binding.btnTestConnection.setOnClickListener { runConnectionTest() }
        binding.btnSaveConnect.setOnClickListener { saveAndReturn() }
        binding.btnCancel.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun updateChannelSelectionUi() {
        setSelected(binding.btnCh4, selectedChannels == 4)
        setSelected(binding.btnCh8, selectedChannels == 8)
        setSelected(binding.btnCh16, selectedChannels == 16)
    }

    private fun updateDefaultGridUi() {
        setSelected(binding.btnDefault1, selectedDefaultGrid == GridMode.SINGLE)
        setSelected(binding.btnDefault4, selectedDefaultGrid == GridMode.QUAD)
        setSelected(binding.btnDefault8, selectedDefaultGrid == GridMode.EIGHT)
        setSelected(binding.btnDefault16, selectedDefaultGrid == GridMode.SIXTEEN)
    }

    private fun setSelected(button: Button, selected: Boolean) {
        button.isSelected = selected
    }

    private fun buildConfigFromForm(): DvrConfig? {
        val host = binding.etHost.text?.toString()?.trim().orEmpty()
        if (host.isBlank()) {
            showTestMessage("Ingresá la IP local del DVR (ej: 192.168.1.108).", R.color.status_error)
            binding.etHost.requestFocus()
            return null
        }

        val username = binding.etUsername.text?.toString()?.trim().orEmpty()
        if (username.isBlank()) {
            showTestMessage("Ingresá el usuario del DVR (normalmente admin).", R.color.status_error)
            binding.etUsername.requestFocus()
            return null
        }

        val rtspPort = binding.etRtspPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 554
        val httpPort = binding.etHttpPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 80
        val password = binding.etPassword.text?.toString().orEmpty()

        return DvrConfig(
            host = host,
            rtspPort = rtspPort,
            httpPort = httpPort,
            username = username,
            password = password,
            totalChannels = selectedChannels,
            defaultGrid = selectedDefaultGrid,
            audioInFullscreen = binding.cbAudioFullscreen.isChecked,
            mainStreamInFullscreen = binding.cbMainStreamFullscreen.isChecked,
            useTcp = binding.cbUseTcp.isChecked
        )
    }

    private fun runConnectionTest() {
        val config = buildConfigFromForm() ?: return
        testJob?.cancel()
        binding.btnTestConnection.isEnabled = false
        showTestMessage("Probando conexión RTSP con ${config.host}:${config.rtspPort}…", R.color.status_connecting)

        testJob = uiScope.launch {
            val result = DahuaLanClient.testRtspConnection(config)
            binding.btnTestConnection.isEnabled = true
            when (result) {
                is ConnectionTestResult.Success -> showTestMessage("✓ ${result.message}", R.color.status_online)
                is ConnectionTestResult.AuthError -> showTestMessage("✕ ${result.message}", R.color.status_error)
                is ConnectionTestResult.NetworkError -> showTestMessage("✕ ${result.message}", R.color.status_error)
            }
        }
    }

    private fun saveAndReturn() {
        val config = buildConfigFromForm() ?: return
        repository.saveConfig(config)
        setResult(RESULT_OK)
        finish()
    }

    private fun showTestMessage(text: String, colorRes: Int) {
        binding.tvTestStatus.visibility = View.VISIBLE
        binding.tvTestStatus.text = text
        binding.tvTestStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    companion object {
        const val EXTRA_FIRST_SETUP = "extra_first_setup"
    }
}

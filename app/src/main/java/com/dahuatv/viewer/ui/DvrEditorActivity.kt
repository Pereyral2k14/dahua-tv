package com.dahuatv.viewer.ui

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ActiveSourceType
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.DvrDevice
import com.dahuatv.viewer.databinding.ActivityDvrEditorBinding
import com.dahuatv.viewer.network.ConnectionTestResult
import com.dahuatv.viewer.network.DahuaLanClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class DvrEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDvrEditorBinding
    private lateinit var repository: ConfigRepository

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var testJob: Job? = null

    private var editingDvrId: String? = null
    private var selectedChannels: Int = 8
    private var passwordVisible: Boolean = false
    private var isFirstSetup: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDvrEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)
        isFirstSetup = intent.getBooleanExtra(EXTRA_FIRST_SETUP, false)
        editingDvrId = intent.getStringExtra(EXTRA_DVR_ID)

        val state = repository.loadAppState()
        val existing = editingDvrId?.let { state.findDvr(it) }

        if (existing != null) {
            binding.tvEditorTitle.text = "Editar ${existing.name}"
            binding.btnSaveDvr.text = "Guardar cambios"
            populateForm(existing)
        } else {
            val nextNumber = state.dvrs.size + 1
            binding.tvEditorTitle.text = if (isFirstSetup) {
                "Configurar primer DVR (Local LAN)"
            } else {
                "Agregar DVR $nextNumber"
            }
            binding.btnSaveDvr.text = if (isFirstSetup) "Guardar y Ver Cámaras" else "Guardar DVR"
            populateForm(DvrDevice(id = UUID.randomUUID().toString(), name = "DVR $nextNumber"))
        }

        binding.btnCancel.visibility = if (isFirstSetup && !state.hasConfiguredDvr) {
            View.GONE
        } else {
            View.VISIBLE
        }

        setupListeners()

        if (existing == null || existing.host.isBlank()) {
            binding.etHost.requestFocus()
        } else {
            binding.btnSaveDvr.requestFocus()
        }
    }

    private fun populateForm(dvr: DvrDevice) {
        binding.etDvrName.setText(dvr.name)
        binding.etHost.setText(dvr.host)
        binding.etRtspPort.setText(dvr.rtspPort.toString())
        binding.etHttpPort.setText(dvr.httpPort.toString())
        binding.etUsername.setText(dvr.username)
        binding.etPassword.setText(dvr.password)
        binding.cbUseTcp.isChecked = dvr.useTcp

        selectedChannels = when {
            dvr.totalChannels <= 4 -> 4
            dvr.totalChannels <= 8 -> 8
            else -> 16
        }
        updateChannelButtons()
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

        binding.btnCh4.setOnClickListener { selectedChannels = 4; updateChannelButtons() }
        binding.btnCh8.setOnClickListener { selectedChannels = 8; updateChannelButtons() }
        binding.btnCh16.setOnClickListener { selectedChannels = 16; updateChannelButtons() }

        binding.btnTestConnection.setOnClickListener { runConnectionTest() }
        binding.btnSaveDvr.setOnClickListener { saveAndReturn() }
        binding.btnCancel.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun updateChannelButtons() {
        setSelected(binding.btnCh4, selectedChannels == 4)
        setSelected(binding.btnCh8, selectedChannels == 8)
        setSelected(binding.btnCh16, selectedChannels == 16)
    }

    private fun setSelected(button: Button, selected: Boolean) {
        button.isSelected = selected
    }

    private fun buildDvrFromForm(): DvrDevice? {
        val host = binding.etHost.text?.toString()?.trim().orEmpty()
        if (host.isBlank()) {
            showStatus("Ingresá la IP local del DVR (ej: 192.168.0.200).", R.color.status_error)
            binding.etHost.requestFocus()
            return null
        }

        val username = binding.etUsername.text?.toString()?.trim().orEmpty()
        if (username.isBlank()) {
            showStatus("Ingresá el usuario del DVR (normalmente admin).", R.color.status_error)
            binding.etUsername.requestFocus()
            return null
        }

        val rawName = binding.etDvrName.text?.toString()?.trim().orEmpty()
        val name = rawName.ifBlank { "DVR ($host)" }
        val rtspPort = binding.etRtspPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 554
        val httpPort = binding.etHttpPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 80
        val password = binding.etPassword.text?.toString().orEmpty()

        return DvrDevice(
            id = editingDvrId ?: UUID.randomUUID().toString(),
            name = name,
            host = host,
            rtspPort = rtspPort,
            httpPort = httpPort,
            username = username,
            password = password,
            totalChannels = selectedChannels,
            useTcp = binding.cbUseTcp.isChecked
        )
    }

    private fun runConnectionTest() {
        val dvr = buildDvrFromForm() ?: return
        testJob?.cancel()
        binding.btnTestConnection.isEnabled = false
        showStatus("Probando conexión RTSP con ${dvr.host}:${dvr.rtspPort}…", R.color.status_connecting)

        testJob = uiScope.launch {
            val result = DahuaLanClient.testRtspConnection(dvr)
            binding.btnTestConnection.isEnabled = true
            when (result) {
                is ConnectionTestResult.Success -> showStatus("✓ ${result.message}", R.color.status_online)
                is ConnectionTestResult.AuthError -> showStatus("✕ ${result.message}", R.color.status_error)
                is ConnectionTestResult.NetworkError -> showStatus("✕ ${result.message}", R.color.status_error)
            }
        }
    }

    private fun saveAndReturn() {
        val dvr = buildDvrFromForm() ?: return
        repository.upsertDvr(dvr)
        if (isFirstSetup) {
            repository.saveActiveSource(ActiveSourceType.DVR, dvr.id)
        }
        setResult(RESULT_OK)
        finish()
    }

    private fun showStatus(text: String, colorRes: Int) {
        binding.tvTestStatus.visibility = View.VISIBLE
        binding.tvTestStatus.text = text
        binding.tvTestStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    companion object {
        const val EXTRA_DVR_ID = "extra_dvr_id"
        const val EXTRA_FIRST_SETUP = "extra_first_setup"
    }
}

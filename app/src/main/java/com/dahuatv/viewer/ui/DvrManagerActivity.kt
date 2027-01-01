package com.dahuatv.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ActiveSourceType
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.DvrDevice
import com.dahuatv.viewer.databinding.ActivityDvrManagerBinding

class DvrManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDvrManagerBinding
    private lateinit var repository: ConfigRepository

    private val editorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        renderDvrList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDvrManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)

        binding.btnAddDvr.setOnClickListener {
            editorLauncher.launch(Intent(this, DvrEditorActivity::class.java))
        }
        binding.btnBack.setOnClickListener {
            finish()
        }

        renderDvrList()
    }

    private fun renderDvrList() {
        val state = repository.loadAppState()
        val dvrs = state.dvrs

        binding.dvrListContainer.removeAllViews()
        binding.tvEmptyDvrs.visibility = if (dvrs.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(this)
        var firstFocusView: View? = null

        dvrs.forEach { dvr ->
            val row = inflater.inflate(R.layout.item_dvr_row, binding.dvrListContainer, false)
            val tvName = row.findViewById<TextView>(R.id.tvDvrName)
            val tvDetails = row.findViewById<TextView>(R.id.tvDvrDetails)
            val btnView = row.findViewById<Button>(R.id.btnViewDvr)
            val btnEdit = row.findViewById<Button>(R.id.btnEditDvr)
            val btnDelete = row.findViewById<Button>(R.id.btnDeleteDvr)

            val isCurrent = state.activeSourceType == ActiveSourceType.DVR && state.activeSourceId == dvr.id
            tvName.text = if (isCurrent) "${dvr.name}  (Activo)" else dvr.name
            val proto = if (dvr.useTcp) "TCP" else "UDP"
            tvDetails.text = "${dvr.host}:${dvr.rtspPort} • ${dvr.totalChannels} canales • ${dvr.username} • $proto"

            btnView.isSelected = isCurrent
            btnView.setOnClickListener {
                repository.saveActiveSource(ActiveSourceType.DVR, dvr.id)
                setResult(RESULT_OK)
                finish()
            }

            btnEdit.setOnClickListener {
                val intent = Intent(this, DvrEditorActivity::class.java).apply {
                    putExtra(DvrEditorActivity.EXTRA_DVR_ID, dvr.id)
                }
                editorLauncher.launch(intent)
            }

            btnDelete.setOnClickListener {
                confirmDelete(dvr)
            }

            if (firstFocusView == null) firstFocusView = btnView
            binding.dvrListContainer.addView(row)
        }

        if (dvrs.isEmpty()) {
            binding.btnAddDvr.requestFocus()
        } else {
            (firstFocusView ?: binding.btnAddDvr).requestFocus()
        }
    }

    private fun confirmDelete(dvr: DvrDevice) {
        val dialog = AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Eliminar ${dvr.name}")
            .setMessage("¿Seguro que querés eliminar «${dvr.name}» (${dvr.host})?\nLas cámaras de este DVR se quitarán de las vistas personalizadas.")
            .setPositiveButton("Eliminar") { _, _ ->
                repository.deleteDvr(dvr.id)
                renderDvrList()
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }
}

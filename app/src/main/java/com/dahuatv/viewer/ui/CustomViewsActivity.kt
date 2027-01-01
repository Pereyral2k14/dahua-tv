package com.dahuatv.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.dahuatv.viewer.R
import com.dahuatv.viewer.data.ActiveSourceType
import com.dahuatv.viewer.data.ConfigRepository
import com.dahuatv.viewer.data.CustomView
import com.dahuatv.viewer.databinding.ActivityCustomViewsBinding

class CustomViewsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCustomViewsBinding
    private lateinit var repository: ConfigRepository

    private val editorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == CustomViewEditorActivity.RESULT_OPEN_NOW) {
            setResult(RESULT_OK)
            finish()
        } else {
            renderViewsList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomViewsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ConfigRepository(this)

        binding.btnAddView.setOnClickListener {
            val state = repository.loadAppState()
            if (state.dvrs.isEmpty()) {
                Toast.makeText(this, "Primero agregá al menos un DVR.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            editorLauncher.launch(Intent(this, CustomViewEditorActivity::class.java))
        }
        binding.btnBack.setOnClickListener { finish() }

        renderViewsList()
    }

    private fun renderViewsList() {
        val state = repository.loadAppState()
        val views = state.customViews
        val validDvrIds = state.dvrs.map { it.id }.toSet()

        binding.viewsListContainer.removeAllViews()
        binding.tvEmptyViews.visibility = if (views.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(this)
        var firstFocusView: View? = null

        views.forEach { view ->
            val row = inflater.inflate(R.layout.item_custom_view_row, binding.viewsListContainer, false)
            val tvName = row.findViewById<TextView>(R.id.tvViewName)
            val tvDetails = row.findViewById<TextView>(R.id.tvViewDetails)
            val btnOpen = row.findViewById<Button>(R.id.btnOpenView)
            val btnEdit = row.findViewById<Button>(R.id.btnEditView)
            val btnDelete = row.findViewById<Button>(R.id.btnDeleteView)

            val isCurrent = state.activeSourceType == ActiveSourceType.CUSTOM && state.activeSourceId == view.id
            tvName.text = if (isCurrent) "${view.name}  (Activa)" else view.name

            val assignedCount = view.activeCameraCount(validDvrIds)
            val dvrNamesUsed = view.normalizedSlots()
                .mapNotNull { slot -> slot?.let { state.findDvr(it.dvrId)?.name } }
                .distinct()
            val dvrSummary = if (dvrNamesUsed.isNotEmpty()) " • ${dvrNamesUsed.joinToString(" + ")}" else ""
            tvDetails.text = "Grilla de ${view.gridMode.cameraCount} cámaras • $assignedCount asignadas$dvrSummary"

            btnOpen.isSelected = isCurrent
            btnOpen.setOnClickListener {
                repository.saveActiveSource(ActiveSourceType.CUSTOM, view.id)
                setResult(RESULT_OK)
                finish()
            }

            btnEdit.setOnClickListener {
                val intent = Intent(this, CustomViewEditorActivity::class.java).apply {
                    putExtra(CustomViewEditorActivity.EXTRA_VIEW_ID, view.id)
                }
                editorLauncher.launch(intent)
            }

            btnDelete.setOnClickListener { confirmDelete(view) }

            if (firstFocusView == null) firstFocusView = btnOpen
            binding.viewsListContainer.addView(row)
        }

        if (views.isEmpty()) {
            binding.btnAddView.requestFocus()
        } else {
            (firstFocusView ?: binding.btnAddView).requestFocus()
        }
    }

    private fun confirmDelete(view: CustomView) {
        val dialog = AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Eliminar ${view.name}")
            .setMessage("¿Seguro que querés eliminar la vista personalizada «${view.name}»?")
            .setPositiveButton("Eliminar") { _, _ ->
                repository.deleteCustomView(view.id)
                renderViewsList()
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }
}

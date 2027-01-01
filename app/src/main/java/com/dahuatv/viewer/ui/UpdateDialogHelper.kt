package com.dahuatv.viewer.ui

import android.app.Activity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.dahuatv.viewer.BuildConfig
import com.dahuatv.viewer.R
import com.dahuatv.viewer.update.AppUpdater
import com.dahuatv.viewer.update.UpdateInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

object UpdateDialogHelper {

    fun showUpdateAvailableDialog(
        activity: Activity,
        scope: CoroutineScope,
        info: UpdateInfo,
        onDismissLater: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val sizeMb = if (info.sizeBytes > 0L) {
            String.format("%.1f MB", info.sizeBytes / (1024.0 * 1024.0))
        } else {
            ""
        }
        val sizeText = if (sizeMb.isNotBlank()) " ($sizeMb)" else ""

        val message = buildString {
            append("Hay una nueva versión disponible de Dahua TV.\n\n")
            append("• Instalada: v${BuildConfig.VERSION_NAME}\n")
            append("• Nueva: v${info.versionName}$sizeText\n\n")
            append("Se descargará e instalará manteniendo tu IP, usuario y contraseña.")
        }

        val dialog = AlertDialog.Builder(activity, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Actualización disponible")
            .setMessage(message)
            .setPositiveButton("Actualizar ahora") { _, _ ->
                startDownloadAndInstall(activity, scope, info)
            }
            .setNegativeButton("Más tarde") { _, _ ->
                onDismissLater?.invoke()
            }
            .setOnCancelListener {
                onDismissLater?.invoke()
            }
            .create()

        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun startDownloadAndInstall(
        activity: Activity,
        scope: CoroutineScope,
        info: UpdateInfo
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val pad = (22 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val tvStatus = TextView(activity).apply {
            text = "Descargando Dahua TV v${info.versionName}…"
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            textSize = 14f
        }
        val progressBar = ProgressBar(
            activity,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            isIndeterminate = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * activity.resources.displayMetrics.density).toInt()
            }
        }

        container.addView(tvStatus)
        container.addView(progressBar)

        var downloadJob: Job? = null

        val progressDialog = AlertDialog.Builder(
            activity,
            androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert
        )
            .setTitle("Descargando actualización")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ ->
                downloadJob?.cancel()
            }
            .create()

        progressDialog.show()

        downloadJob = scope.launch {
            val result = AppUpdater.downloadApk(
                context = activity,
                apkUrl = info.apkUrl,
                expectedSizeBytes = info.sizeBytes
            ) { percent, downloaded, total ->
                if (percent >= 0) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = percent
                    val dlMb = downloaded / (1024.0 * 1024.0)
                    val totMb = total / (1024.0 * 1024.0)
                    tvStatus.text = String.format(
                        "Descargando v%s… %d%% (%.1f / %.1f MB)",
                        info.versionName, percent, dlMb, totMb
                    )
                } else {
                    progressBar.isIndeterminate = true
                    val dlMb = downloaded / (1024.0 * 1024.0)
                    tvStatus.text = String.format("Descargando v%s… %.1f MB", info.versionName, dlMb)
                }
            }

            if (progressDialog.isShowing) {
                progressDialog.dismiss()
            }

            result.onSuccess { apkFile ->
                runCatching {
                    AppUpdater.launchInstaller(activity, apkFile)
                }.onFailure { err ->
                    showErrorDialog(
                        activity,
                        "No se pudo abrir el instalador: ${err.localizedMessage ?: "error desconocido"}"
                    )
                }
            }.onFailure { err ->
                showErrorDialog(
                    activity,
                    "No se pudo descargar la actualización. Verificá la conexión a internet.\n(${err.localizedMessage ?: "error de red"})"
                )
            }
        }
    }

    private fun showErrorDialog(activity: Activity, message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Error de actualización")
            .setMessage(message)
            .setPositiveButton("Entendido", null)
            .show()
    }
}

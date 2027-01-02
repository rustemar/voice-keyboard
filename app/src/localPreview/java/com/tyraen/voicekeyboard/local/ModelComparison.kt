package com.tyraen.voicekeyboard.local

import android.content.DialogInterface
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.local.LocalModels.Model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val COMPARISON_SECONDS = 30

/** Explicit opt-in, one new microphone sample, no queue, clipboard or saved transcript. */
internal class ModelComparison(
    private val activity: LocalSetupActivity,
    private val scope: CoroutineScope
) {
    private val app = activity.application as LocalPreviewApp
    private val capture = MicrophoneCaptureSession(activity)
    private var dialog: AlertDialog? = null
    private var timer: Job? = null
    private var worker: Job? = null

    fun choose(models: List<Model>, target: String?) {
        val checked = BooleanArray(models.size) { models[it].engine != Engine.WHISPER }
        val routes = models.associateWith { model ->
            if (target == null) app.language(model) else LanguagePlan.route(model, target)
        }
        val choices = models.map { model ->
            val code = routes.getValue(model)
            val language = if (model.engine == Engine.GIGA) "RU + EN"
                else if (code == "auto") activity.getString(R.string.local_auto) else LocalLanguageNames.display(activity, code)
            "${model.title} · $language"
        }
        val picker = AlertDialog.Builder(activity)
            .setTitle(R.string.local_compare)
            .setMultiChoiceItems(choices.toTypedArray(), checked) { d, _, _ ->
                (d as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = checked.count { it } >= 2
            }
            .setPositiveButton(R.string.local_record) { _, _ ->
                start(models.filterIndexed { i, _ -> checked[i] }, routes)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog = picker
        // Give the time limit and deletion notice before opening the microphone.
        picker.getButton(DialogInterface.BUTTON_POSITIVE).apply {
            isEnabled = checked.count { it } >= 2
            contentDescription = "$text. ${remaining(COMPARISON_SECONDS)}"
        }
    }

    private fun start(models: List<Model>, routes: Map<Model, String>) {
        val ok = capture.beginPcm({}, null, onUnexpectedStop = {
            cancel()
            activity.captureError()
        })
        if (!ok) {
            activity.captureError()
            return
        }
        val progress = AlertDialog.Builder(activity)
            .setTitle(R.string.local_recording)
            .setMessage("")
            .setPositiveButton(R.string.local_finish, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { stop() }
            .show()
        dialog = progress
        // Don't read the changing countdown into the recording. Keep the title and controls accessible.
        val message = progress.findViewById<View>(android.R.id.message)
        message?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        progress.setMessage(remaining(COMPARISON_SECONDS))
        progress.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val finish = progress.getButton(DialogInterface.BUTTON_POSITIVE)
        finish.setOnClickListener {
            if (!capture.isActive) return@setOnClickListener
            timer?.cancel()
            finish.visibility = View.GONE
            val pending = capture.finalizeAsync()
            progress.setTitle(R.string.local_compare)
            progress.setMessage(activity.getString(R.string.status_transcribing))
            message?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            worker = scope.launch {
                try {
                    val file = pending.result.await()
                    if (file == null || pending.durationMs < MicrophoneCaptureSession.MIN_CAPTURE_MS) {
                        progress.setMessage(activity.getString(R.string.local_capture_error))
                        return@launch
                    }
                    val results = StringBuilder(activity.getString(R.string.local_cold, pending.durationMs / 1000.0))
                    for (model in models) {
                        progress.setMessage("$results\n\n${model.title}…")
                        val line = try {
                            val result = LocalRecognition.run(app, model, file, routes.getValue(model),
                                pending.durationMs, coldStart = true)
                            activity.getString(R.string.local_score, model.title, result.elapsedMs / 1000.0,
                                result.text.ifEmpty { activity.getString(R.string.local_empty) })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            activity.getString(R.string.local_failed_model, model.title)
                        } catch (_: LinkageError) {
                            activity.getString(R.string.local_failed_model, model.title)
                        }
                        results.append("\n\n").append(line)
                    }
                    progress.setMessage(results)
                } finally {
                    pending.cancel()
                    progress.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    progress.getButton(DialogInterface.BUTTON_NEGATIVE).setText(android.R.string.ok)
                }
            }
        }
        timer = scope.launch {
            for (seconds in COMPARISON_SECONDS - 1 downTo 0) {
                delay(1_000)
                if (seconds == 0) finish.performClick() else progress.setMessage(remaining(seconds))
            }
        }
    }

    private fun remaining(seconds: Int) = activity.getString(R.string.local_countdown, seconds)

    private fun stop() {
        timer?.cancel()
        worker?.cancel()
        capture.abort()
    }

    fun cancel() {
        stop()
        dialog?.dismiss()
        dialog = null
    }
}

package com.tyraen.voicekeyboard.feature.ime

import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.updatePadding
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.recognition.RecognitionDraftController

/**
 * Dark panel shown in place of the keyboard while a caller's external dictation request runs.
 * It has no mode/settings controls: Stop finishes the dictation, Cancel discards it.
 */
internal class ForcedDictationPanel(
    val root: View,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit
) {
    val panel: View = root.findViewById(R.id.imeExternalPanel)
    private val status: TextView = root.findViewById(R.id.imeExternalStatus)
    private val stateIcon: ImageView = root.findViewById(R.id.imeExternalStateIcon)
    private val progress: ProgressBar = root.findViewById(R.id.imeExternalProgress)
    private val stop: Button = root.findViewById(R.id.btnImeExternalStop)
    private val cancel: Button = root.findViewById(R.id.btnImeExternalCancel)
    private val draftController = RecognitionDraftController(
        root.findViewById(R.id.imeExternalDraftCard),
        root.findViewById(R.id.imeExternalDraftScroll),
        root.findViewById(R.id.imeExternalDraftText)
    )
    private val baseBottom = panel.paddingBottom
    private var capturing: InputPhase.Capturing? = null
    private var displayedSeconds = -1L

    init {
        stop.setOnClickListener { onStop() }
        cancel.setOnClickListener { onCancel() }
        renderInitial()
    }

    /** The panel is exactly as tall as the keyboard slot that was replaced. */
    fun applyHeight(heightPx: Int) {
        if (heightPx <= 0) return
        val params = panel.layoutParams
        if (params.height == heightPx) return
        params.height = heightPx
        panel.layoutParams = params
    }

    /** Extra bottom padding keeps the controls above the gesture navigation area. */
    fun updateBottomInset(insetPx: Int) {
        panel.updatePadding(bottom = baseBottom + insetPx.coerceAtLeast(0))
    }

    fun renderDraft(value: String?) = draftController.render(value)

    fun onAmplitude() {
        val phase = capturing ?: return
        val seconds = phase.secondsAt(SystemClock.elapsedRealtime())
        if (seconds != displayedSeconds) renderCapturing(phase)
    }

    fun renderInitial() {
        capturing = null
        status.setText(R.string.status_recording)
        stateIcon.setColorFilter(ContextCompat.getColor(root.context, R.color.recognition_sheet_accent))
        progress.visibility = View.INVISIBLE
        // Enabled by renderCapturing once the microphone actually starts; Cancel stays available.
        stop.isEnabled = false
        stop.setText(R.string.test_stop)
        cancel.isEnabled = true
    }

    fun renderCapturing(phase: InputPhase.Capturing) {
        capturing = phase
        val seconds = phase.secondsAt(SystemClock.elapsedRealtime())
        displayedSeconds = seconds
        val label = phase.label(
            status.context.getString(R.string.status_recording),
            seconds,
            status.resources.configuration.locales[0]
        )
        status.text = label
        stateIcon.setColorFilter(ContextCompat.getColor(root.context, R.color.recognition_recording))
        progress.visibility = View.INVISIBLE
        stop.isEnabled = true
        stop.setText(R.string.test_stop)
        cancel.isEnabled = true
    }

    fun renderTranscribing() {
        capturing = null
        status.setText(R.string.status_transcribing)
        stateIcon.setColorFilter(ContextCompat.getColor(root.context, R.color.recognition_transcribing))
        progress.visibility = View.VISIBLE
        stop.isEnabled = false
        stop.setText(R.string.status_transcribing)
        cancel.isEnabled = true
    }

    fun renderFailed(messageRes: Int) {
        capturing = null
        status.setText(messageRes)
        stateIcon.setColorFilter(ContextCompat.getColor(root.context, R.color.recognition_warning))
        progress.visibility = View.INVISIBLE
        stop.isEnabled = false
        cancel.isEnabled = true
    }
}

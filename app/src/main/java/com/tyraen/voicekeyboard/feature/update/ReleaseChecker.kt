package com.tyraen.voicekeyboard.feature.update

import android.app.Activity
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

class ReleaseChecker(client: OkHttpClient) {

    companion object {
        // The API returns 30 releases a page by default; 100 keeps the combined notes complete for
        // anyone many versions behind, still in one unauthenticated request.
        private const val RELEASES_URL =
            "https://api.github.com/repos/rustemar/voice-keyboard/releases?per_page=100"
        private val RELEASE_HEADING = Regex("^v\\d+(\\.\\d+)+ — .*")
    }

    private val http = client.newBuilder().followRedirects(false).build()
    private val downloader = ApkDownload(http)
    private val downloadScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** The running update download, its progress dialog and the screen that owns both. */
    private var downloadJob: Job? = null
    private var downloadDialog: AlertDialog? = null
    private var downloadOwner: Context? = null

    /**
     * Stops an update download: the dialog's Cancel button, and the settings screen going away
     * (the dialog belongs to it, and a result arriving after it is gone was dropped anyway).
     * With an [owner], only a download started from that screen is stopped.
     */
    fun cancelDownload(owner: Context? = null) {
        if (owner != null && owner !== downloadOwner) return
        downloadJob?.cancel()
        downloadDialog?.takeIf { it.isShowing }?.dismiss()
        downloadJob = null
        downloadDialog = null
        downloadOwner = null
    }

    suspend fun checkForUpdate(context: Context, showUpToDate: Boolean = false) {
        val currentVersion = getCurrentVersion(context) ?: return
        val releases = try {
            fetchNewerReleases(currentVersion)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            DiagnosticLog.recordFailure("ReleaseChecker", "Failed to check for updates", e)
            if (showUpToDate) withContext(Dispatchers.Main) {
                val message = if (e is InvalidUpdate || e is IllegalArgumentException || e is org.json.JSONException)
                    R.string.update_verification_failed else R.string.update_check_failed
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
            return
        }

        withContext(Dispatchers.Main) {
            if (releases.isNotEmpty()) {
                presentUpdateDialog(context, releases)
            } else if (showUpToDate) {
                Toast.makeText(context, R.string.update_no_updates, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private suspend fun fetchNewerReleases(currentVersion: String): List<ReleaseDetails> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(RELEASES_URL)
                .header("Accept", "application/vnd.github+json")
                .build()

            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException("GitHub release check failed (${response.code})")
                val source = response.body?.source() ?: throw InvalidUpdate()
                // Bound the decoded catalog as well as the downloaded application.
                if (source.request(2L * 1024 * 1024 + 1)) throw InvalidUpdate()
                parseReleases(JSONArray(source.readUtf8()), currentVersion)
            }
        }

    internal fun parseReleases(array: JSONArray, currentVersion: String): List<ReleaseDetails> {
        val newer = mutableListOf<Pair<String, JSONObject>>()
        for (index in 0 until array.length()) {
            val json = array.getJSONObject(index)
            if (json.opt("draft") != false || json.opt("prerelease") != false) continue
            val tag = json.getString("tag_name")
            val version = tag.removePrefix("v")
            if (!tag.startsWith("v") || !VERSION.matches(version) || !isVersionNewer(version, currentVersion)) continue

            newer.add(version to json)
        }
        // Historical releases only contribute notes. Their assets may predate GitHub digests.
        newer.sortWith { a, b -> compareVersions(b.first, a.first) }
        return newer.mapIndexed { index, (version, json) ->
            val asset = if (index == 0) UpdateAsset.fromRelease(json, version) else null
            ReleaseDetails(version, asset, ownNotes(json.optString("body")))
        }
    }

    private fun getCurrentVersion(context: Context): String? {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) {
            null
        }
    }

    internal fun isVersionNewer(remote: String, local: String): Boolean = compareVersions(remote, local) > 0

    /**
     * Only the release's own notes. Bodies published before v1.9.2 carried every older section too
     * ("v1.9.0 — …" headings further down), and the dialog joins the notes of every newer release,
     * so a user several versions behind read the same notes twice.
     */
    internal fun ownNotes(body: String): String =
        body.replace("\r\n", "\n").lineSequence()
            .takeWhile { !RELEASE_HEADING.matches(it) }
            .joinToString("\n")
            .trim()

    /**
     * Numeric comparison of dotted versions, so 1.10.0 sorts above 1.9.3 (a string sort would not).
     * A suffix after '-' is ignored: "1.7.2-rc1" and a fork's "1.9.1-jf.6" count as 1.7.2 and 1.9.1.
     */
    internal fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val ap = parts(a)
        val bp = parts(b)
        for (i in 0 until maxOf(ap.size, bp.size)) {
            val cmp = ap.getOrElse(i) { 0 }.compareTo(bp.getOrElse(i) { 0 })
            if (cmp != 0) return cmp
        }
        return 0
    }

    private fun presentUpdateDialog(context: Context, releases: List<ReleaseDetails>) {
        val latest = releases.first()

        val message = buildString {
            append(context.getString(R.string.update_new_version, latest.version))
            // Shown on every offer, manual check included: the user has to know this APK comes
            // straight from the developer and carries none of the store's checks.
            append("\n\n")
            append(context.getString(R.string.update_source_disclosure))
            for (release in releases) {
                append("\n\n--- v${release.version} ---\n")
                if (release.changeNotes.isNotBlank()) {
                    append(release.changeNotes)
                }
            }
        }

        val spanned = renderClickableLinks(context, message)

        val textView = TextView(context).apply {
            text = spanned
            movementMethod = LinkMovementMethod.getInstance()
            setTextIsSelectable(true)
            setPadding(48, 32, 48, 16)
            setTextColor(context.resources.getColor(R.color.text_primary, context.theme))
            textSize = 15f
        }

        val scrollView = ScrollView(context).apply {
            addView(textView)
        }

        val builder = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.update_available))
            .setView(scrollView)
            .setNegativeButton(context.getString(R.string.update_later), null)

        if (latest.asset != null) {
            builder.setPositiveButton(context.getString(R.string.update_button)) { _, _ ->
                startDownload(context, latest.asset)
            }
        } else {
            builder.setPositiveButton(context.getString(R.string.update_open_browser)) { _, _ ->
                LinkOpener.open(context, latest.pageUrl)
            }
        }

        builder.show()
    }

    private fun renderClickableLinks(context: Context, text: String): SpannableStringBuilder {
        // Build spans in display order. Replacing earlier Markdown links after collecting
        // offsets would move later labels and could even place a span outside the text.
        val links = Regex("""\[([^\[\]\n]+)]\(([^()\s]+)\)|(https://\S+)""")
        val result = SpannableStringBuilder()
        var cursor = 0
        for (match in links.findAll(text)) {
            val url = safeLink(match.groupValues[2].ifEmpty { match.value }) ?: continue
            result.append(text, cursor, match.range.first)
            val start = result.length
            result.append(match.groupValues[1].ifEmpty { match.value })
            result.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    LinkOpener.open(context, url)
                }
            }, start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            cursor = match.range.last + 1
        }
        return result.append(text, cursor, text.length)
    }

    internal fun safeLink(raw: String): String? {
        if (!raw.startsWith("https://", ignoreCase = true) || raw.any { it <= ' ' || it == '\\' }) return null
        return raw.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty()
        }?.toString()
    }

    private fun startDownload(context: Context, asset: UpdateAsset) {
        val activity = context as? Activity ?: return
        val progressText = TextView(context).apply {
            text = context.getString(R.string.update_downloading_progress, 0)
            setPadding(48, 32, 48, 0)
            setTextColor(0xFFCCCCCC.toInt())
        }

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            setPadding(48, 16, 48, 32)
            max = 100
            progress = 0
        }

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(progressText)
            addView(progressBar)
        }

        // Cancel has to stop the download for real: it used to only close the dialog, and the
        // install prompt still appeared once the file was in.
        cancelDownload()
        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.update_downloading))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(context.getString(R.string.update_cancel)) { _, _ -> cancelDownload() }
            .show()
        downloadDialog = dialog
        downloadOwner = context

        downloadJob = downloadScope.launch {
            var rejected = false
            val file = try {
                withContext(Dispatchers.IO) {
                    downloader.download(context.cacheDir, asset, { apk ->
                        ApkVerifier.isTrustedUpdate(context, apk, asset.version)
                    }) { percent ->
                        activity.runOnUiThread {
                            if (downloadDialog === dialog && !activity.isFinishing && !activity.isDestroyed) {
                                progressBar.progress = percent
                                progressText.text = context.getString(R.string.update_downloading_progress, percent)
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                rejected = error is InvalidUpdate
                DiagnosticLog.recordFailure("ReleaseChecker", "Update failed", error)
                null
            }
            if (downloadDialog !== dialog) return@launch

            downloadJob = null
            downloadDialog = null
            downloadOwner = null
            if (activity.isFinishing || activity.isDestroyed) return@launch
            dialog.dismiss()

            if (file != null) {
                ApkInstaller.promptInstall(context, file)
            } else {
                AlertDialog.Builder(context)
                    .setTitle(context.getString(R.string.update_download_failed))
                    .setMessage(if (rejected) R.string.update_verification_failed else R.string.update_download_failed_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }
}

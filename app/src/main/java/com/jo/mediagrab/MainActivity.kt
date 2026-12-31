package com.jo.mediagrab

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val downloadExecutor = Executors.newFixedThreadPool(2)
    private val compressExecutor = Executors.newSingleThreadExecutor()
    private val logLines = mutableListOf<String>()

    private lateinit var urlInput: TextInputEditText
    private lateinit var presetSpinner: Spinner
    private lateinit var playlistCheck: CheckBox
    private lateinit var subsCheck: CheckBox
    private lateinit var audioLangsInput: EditText
    private lateinit var subLangsInput: EditText
    private lateinit var trimStartInput: EditText
    private lateinit var trimEndInput: EditText
    private lateinit var queueStatusText: TextView

    private lateinit var compressPresetSpinner: Spinner
    private lateinit var compressStatusText: TextView

    private val presets = listOf(
        "1080p MP4 (Best compat)",
        "720p MP4 (Smaller)",
        "Best Video+Audio (MKV)",
        "Audio OPUS (Best quality/MB)",
        "Audio M4A (Modern compat)",
        "Audio MP3 (Universal)"
    )

    private val compressPresets = listOf(
        "1080p Balanced (Compact MP4)",
        "720p Fast & Small (Compact MP4)",
        "Original Res (Light compress)"
    )

    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) startVideoCompression(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        presetSpinner = findViewById(R.id.presetSpinner)
        playlistCheck = findViewById(R.id.playlistCheck)
        subsCheck = findViewById(R.id.subsCheck)
        audioLangsInput = findViewById(R.id.audioLangsInput)
        subLangsInput = findViewById(R.id.subLangsInput)
        trimStartInput = findViewById(R.id.trimStartInput)
        trimEndInput = findViewById(R.id.trimEndInput)
        queueStatusText = findViewById(R.id.queueStatusText)
        compressPresetSpinner = findViewById(R.id.compressPresetSpinner)
        compressStatusText = findViewById(R.id.compressStatusText)

        presetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presets)
        compressPresetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, compressPresets)

        val tabLayout: TabLayout = findViewById(R.id.tabLayout)
        val downloadPane: View = findViewById(R.id.downloadPane)
        val compressPane: View = findViewById(R.id.compressPane)
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val isDl = tab.position == 0
                downloadPane.visibility = if (isDl) View.VISIBLE else View.GONE
                compressPane.visibility = if (isDl) View.GONE else View.VISIBLE
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        findViewById<MaterialButton>(R.id.queueBtn).setOnClickListener { enqueueUrls() }
        findViewById<MaterialButton>(R.id.updateYtdlpBtn).setOnClickListener { updateYtDlp() }
        findViewById<MaterialButton>(R.id.pickVideoBtn).setOnClickListener { pickVideoLauncher.launch("video/*") }

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun updateYtDlp() {
        val btn = findViewById<MaterialButton>(R.id.updateYtdlpBtn)
        btn.isEnabled = false
        appendStatus("Updating yt-dlp…")
        downloadExecutor.submit {
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(
                    applicationContext,
                    YoutubeDL.UpdateChannel.STABLE
                )
                appendStatus("yt-dlp update: ${status?.name ?: "OK"}")
            } catch (e: Exception) {
                appendStatus("yt-dlp update error: ${e.message}")
            } finally {
                runOnUiThread { btn.isEnabled = true }
            }
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            urlInput.setText(shared)
        }
    }

    private fun appendStatus(msg: String) {
        runOnUiThread {
            logLines.add(0, msg)
            if (logLines.size > 15) logLines.removeLast()
            queueStatusText.text = logLines.joinToString("\n")
        }
    }

    private fun enqueueUrls() {
        val raw = urlInput.text?.toString()?.trim().orEmpty()
        val urls = raw.split(Regex("\\s+")).filter { it.startsWith("http://") || it.startsWith("https://") }
        if (urls.isEmpty()) {
            appendStatus("Enter a valid http/https URL")
            return
        }

        val presetIdx = presetSpinner.selectedItemPosition
        val allowPlaylist = playlistCheck.isChecked
        val wantSubs = subsCheck.isChecked
        val audioLangs = audioLangsInput.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val subLangs = subLangsInput.text.toString().trim().ifEmpty { "en.*,en" }
        val trimS = trimStartInput.text.toString().trim()
        val trimE = trimEndInput.text.toString().trim()

        val outDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MediaGrab"
        ).apply { mkdirs() }

        urls.forEach { url ->
            appendStatus("Queued: $url")
            downloadExecutor.submit {
                try {
                    val req = YoutubeDLRequest(url)
                    req.addOption("-o", File(outDir, "%(title).80B [%(id)s].%(ext)s").absolutePath)
                    req.addOption(if (allowPlaylist) "--yes-playlist" else "--no-playlist")
                    req.addOption("--no-mtime")

                    when (presetIdx) {
                        0 -> {
                            req.addOption("-f", buildVideoFormat("1080", audioLangs))
                            if (audioLangs.size > 1) req.addOption("--audio-multistreams")
                            req.addOption("--merge-output-format", "mp4")
                        }
                        1 -> {
                            req.addOption("-f", buildVideoFormat("720", audioLangs))
                            if (audioLangs.size > 1) req.addOption("--audio-multistreams")
                            req.addOption("--merge-output-format", "mp4")
                        }
                        2 -> {
                            req.addOption("-f", buildVideoFormat(null, audioLangs))
                            if (audioLangs.size > 1) req.addOption("--audio-multistreams")
                            req.addOption("--merge-output-format", "mkv")
                        }
                        3 -> {
                            req.addOption("-x")
                            req.addOption("--audio-format", "opus")
                            req.addOption("--audio-quality", "0")
                        }
                        4 -> {
                            req.addOption("-x")
                            req.addOption("--audio-format", "m4a")
                            req.addOption("--audio-quality", "0")
                        }
                        5 -> {
                            req.addOption("-x")
                            req.addOption("--audio-format", "mp3")
                            req.addOption("--audio-quality", "0")
                        }
                    }

                    if (wantSubs && presetIdx <= 2) {
                        req.addOption("--write-subs")
                        req.addOption("--write-auto-subs")
                        req.addOption("--sub-langs", subLangs)
                        req.addOption("--embed-subs")
                    }

                    if (trimS.isNotEmpty() || trimE.isNotEmpty()) {
                        val s = trimS.ifEmpty { "0" }
                        val e = trimE.ifEmpty { "inf" }
                        req.addOption("--download-sections", "*$s-$e")
                        req.addOption("--force-keyframes-at-cuts")
                    }

                    YoutubeDL.getInstance().execute(req) { progress, _, line ->
                        if (progress >= 0) appendStatus("Downloading ${progress.toInt()}% • $line")
                    }
                    appendStatus("Done -> ${outDir.absolutePath}")
                } catch (e: Exception) {
                    appendStatus("Error: ${e.message}")
                }
            }
        }
        urlInput.setText("")
    }

    private fun buildVideoFormat(maxHeight: String?, langs: List<String>): String {
        val v = if (maxHeight != null) "bv*[height<=$maxHeight]" else "bv*"
        return when {
            langs.size > 1 -> "$v+${langs.joinToString("+") { "ba[language=$it]" }}/$v+ba/b"
            langs.size == 1 -> "$v+ba[language=${langs[0]}]/$v+ba/b"
            maxHeight != null -> "$v+ba/b[height<=$maxHeight]/b"
            else -> "bv*+ba/b"
        }
    }

    private fun startVideoCompression(uri: Uri) {
        val idx = compressPresetSpinner.selectedItemPosition
        runOnUiThread { compressStatusText.text = "Copying input & starting FFmpeg…" }
        compressExecutor.submit {
            val tempIn = File(cacheDir, "compress_in_${System.currentTimeMillis()}.mp4")
            val tempOut = File(cacheDir, "compress_out_${System.currentTimeMillis()}.mp4")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    tempIn.outputStream().use { output -> input.copyTo(output) }
                }

                val ffmpegBin = File(applicationInfo.nativeLibraryDir, "libffmpeg.so")
                val envPath = applicationInfo.nativeLibraryDir

                // Check which H.264/HEVC encoder is compiled into bundled libffmpeg.so
                val encProc = ProcessBuilder(listOf(ffmpegBin.absolutePath, "-encoders"))
                    .apply { environment()["LD_LIBRARY_PATH"] = envPath }
                    .redirectErrorStream(true)
                    .start()
                val encOut = encProc.inputStream.bufferedReader().readText()
                encProc.waitFor()

                val vCodecArgs = when {
                    encOut.contains("libx264") -> listOf("-c:v", "libx264", "-crf", "24", "-preset", "fast")
                    encOut.contains("h264_mediacodec") -> listOf("-c:v", "h264_mediacodec", "-b:v", "2500k")
                    else -> listOf("-c:v", "mpeg4", "-q:v", "5")
                }

                val scaleArgs = when (idx) {
                    0 -> listOf("-vf", "scale='min(1920,iw)':-2")
                    1 -> listOf("-vf", "scale='min(1280,iw)':-2")
                    else -> emptyList()
                }

                val cmd = listOf(ffmpegBin.absolutePath, "-y", "-i", tempIn.absolutePath) +
                    scaleArgs +
                    vCodecArgs +
                    listOf("-c:a", "aac", "-b:a", "128k", tempOut.absolutePath)

                val pb = ProcessBuilder(cmd)
                    .apply { environment()["LD_LIBRARY_PATH"] = envPath }
                    .redirectErrorStream(true)
                val proc = pb.start()
                val logTail = proc.inputStream.bufferedReader().readLines().takeLast(4)
                val exit = proc.waitFor()

                if (exit == 0 && tempOut.exists() && tempOut.length() > 0) {
                    val savedName = "MediaGrab_${System.currentTimeMillis()}.mp4"
                    val savedLoc = saveVideoToMovies(tempOut, savedName)
                    val mb = tempOut.length() / (1024.0 * 1024.0)
                    runOnUiThread {
                        compressStatusText.text = "Saved (${String.format("%.1f", mb)} MB): $savedLoc"
                    }
                } else {
                    val errText = logTail.joinToString("\n").ifEmpty { "FFmpeg exited with code $exit" }
                    runOnUiThread { compressStatusText.text = "Error ($exit):\n$errText" }
                }
            } catch (e: Exception) {
                runOnUiThread { compressStatusText.text = "Compression error: ${e.message}" }
            } finally {
                tempIn.delete()
                tempOut.delete()
            }
        }
    }

    private fun saveVideoToMovies(src: File, displayName: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MediaGrab")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                return "Movies/MediaGrab/$displayName"
            }
        }
        val outDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            "MediaGrab"
        ).apply { mkdirs() }
        val dst = File(outDir, displayName)
        src.copyTo(dst, overwrite = true)
        return dst.absolutePath
    }
}

package com.nsunr.runtime

import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.provider.OpenableColumns
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.util.Log
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread
import java.util.concurrent.Executors

class MainActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var importButton: Button
    private lateinit var launchButton: Button
    private lateinit var runtimeButton: Button
    private lateinit var surface: SurfaceView
    private lateinit var installer: RuntimeInstaller
    private lateinit var gameImporter: GameDataImporter

    @Volatile private var runtimePayloadInstalled = false
    @Volatile private var gameImported = false
    @Volatile private var importInProgress = false
    private val processStopExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "nsunr-process-stop").apply { isDaemon = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = 5894 or 1024 or 512 or 4096

        installer = RuntimeInstaller(this)
        gameImporter = GameDataImporter(this)
        surface = SurfaceView(this).also { it.holder.addCallback(this) }

        status = TextView(this).apply {
            text = "Memeriksa payload runtime"
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 8)
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        importButton = Button(this).apply {
            text = "Impor folder game"
            setOnClickListener { chooseGameFolder() }
        }
        launchButton = Button(this).apply {
            text = "Jalankan game (belum siap)"
            isEnabled = false
        }
        runtimeButton = Button(this).apply {
            text = "Impor payload .tzst"
            setOnClickListener { chooseRuntimePayload() }
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(importButton, LinearLayout.LayoutParams(0, 52, 1f))
                addView(launchButton, LinearLayout.LayoutParams(0, 52, 1f))
            }, LinearLayout.LayoutParams(-1, 52))
            addView(runtimeButton, LinearLayout.LayoutParams(-1, 48))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xDD101010.toInt())
            addView(status, LinearLayout.LayoutParams(-1, 76))
            addView(progress, LinearLayout.LayoutParams(-1, 8))
            addView(buttonRow, LinearLayout.LayoutParams(-1, 104))
        }

        gameImported = File(filesDir, "rootfs/drive_c/game").listFiles().orEmpty().any {
            it.isFile && it.name.equals("NSUNSR.exe", ignoreCase = true)
        }

        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        // Touch controls remain hidden until an actual host-input bridge is wired.
        root.addView(TouchHudOverlayView(this).apply { visibility = View.GONE },
            FrameLayout.LayoutParams(-1, -1))
        root.addView(panel, FrameLayout.LayoutParams(-1, 188, Gravity.TOP))
        setContentView(root)

        thread(name = "runtime-installer") {
            try {
                val installed = installer.installIfNeeded { update ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        status.text = update.status
                        if (update.percent >= 0) {
                            progress.isIndeterminate = false
                            progress.progress = update.percent
                        }
                    }
                }
                runtimePayloadInstalled = installed
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = if (installed) {
                        "Payload ada; kompatibilitas Bionic/glibc dan backend belum tervalidasi"
                    } else {
                        "APK shell siap. Payload runtime ARM64 belum tersedia."
                    }
                    progress.visibility = if (installed) View.VISIBLE else View.GONE
                    updateLaunchState()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        status.text = "Instalasi payload gagal: ${error.message}"
                        progress.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun chooseGameFolder() {
        if (importInProgress) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        startActivityForResult(intent, REQUEST_GAME_FOLDER)
    }

    @Deprecated("Uses the platform document-tree picker for broad API 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQUEST_RUNTIME_PAYLOAD) {
            installSelectedRuntime(data)
            return
        }
        if (requestCode != REQUEST_GAME_FOLDER) return
        val uri: Uri = data?.data ?: return

        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (error: SecurityException) {
            status.text = "Izin folder tidak dapat disimpan: ${error.message}"
            return
        }

        importInProgress = true
        importButton.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        status.text = "Menyalin folder game ke penyimpanan aplikasi..."

        thread(name = "game-folder-import") {
            try {
                val result = gameImporter.importFromTree(uri) { update ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        status.text = "${update.message} • ${update.filesCopied} file • ${update.bytesCopied} byte"
                    }
                }
                gameImported = true
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    importInProgress = false
                    importButton.isEnabled = true
                    status.text = "Game terimpor (${result.filesCopied} file, PE ${result.executableArchitecture}). Runtime/display belum siap."
                    progress.visibility = if (runtimePayloadInstalled) View.VISIBLE else View.GONE
                    updateLaunchState()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    importInProgress = false
                    importButton.isEnabled = true
                    status.text = "Impor game gagal: ${error.message}"
                    progress.visibility = View.GONE
                }
            }
        }
    }


    private fun chooseRuntimePayload() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_RUNTIME_PAYLOAD)
    }

    private fun installSelectedRuntime(data: Intent?) {
        val selected = ArrayList<Uri>()
        data?.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) selected.add(clip.getItemAt(i).uri)
        } ?: data?.data?.let { selected.add(it) }
        if (selected.size != 2) {
            status.text = "Pilih dua file sekaligus: payload .tzst dan checksum .sha256"
            return
        }
        fun nameOf(uri: Uri): String {
            var cursor: Cursor? = null
            return try {
                cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                if (cursor != null && cursor.moveToFirst()) {
                    cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)).orEmpty()
                } else ""
            } finally {
                cursor?.close()
            }
        }
        val archive = selected.firstOrNull { nameOf(it).endsWith(".tzst", true) }
        val checksum = selected.firstOrNull { nameOf(it).endsWith(".sha256", true) }
        if (archive == null || checksum == null) {
            status.text = "Format file salah: wajib satu .tzst dan satu .sha256"
            return
        }
        runtimeButton.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        status.text = "Memverifikasi dan memasang runtime..."
        thread(name = "external-runtime-installer") {
            try {
                val installed = installer.installExternalPayload(archive, checksum) { update ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) status.text = update.status
                    }
                }
                runtimePayloadInstalled = installed
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    runtimeButton.isEnabled = true
                    status.text = if (installed) {
                        "Payload terpasang; Wine dan backend belum tervalidasi"
                    } else "Payload tidak terpasang"
                    updateLaunchState()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    runtimeButton.isEnabled = true
                    status.text = "Instalasi payload gagal: ${error.message}"
                }
            }
        }
    }

    private fun updateLaunchState() {
        // Launch remains disabled until the Android graphics/audio bridge and a
        // Bionic-compatible runtime payload have been validated on real hardware.
        launchButton.isEnabled = false
        launchButton.text = when {
            !gameImported -> "Pilih folder game dahulu"
            !runtimePayloadInstalled -> "Runtime belum tersedia"
            else -> "Backend grafis/audio belum siap"
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = updateBridge(holder.surface)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
        updateBridge(holder.surface)
    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    private fun updateBridge(surface: Surface) {
        val result = DisplayAudioBridge(File(filesDir, "rootfs")).inspect(surface)
        if (runtimePayloadInstalled && !isFinishing && !isDestroyed) {
            status.text = result.detail
        }
    }

    private fun requestRuntimeStop() {
        runCatching {
            processStopExecutor.execute {
                runCatching { NativeBridge.stopRuntime() }
                    .onFailure { error -> Log.e("NSUNR", "Runtime stop failed", error) }
            }
        }.onFailure { error -> Log.e("NSUNR", "Unable to schedule runtime stop", error) }
    }

    override fun onPause() {
        requestRuntimeStop()
        super.onPause()
    }

    override fun onDestroy() {
        requestRuntimeStop()
        processStopExecutor.shutdown()
        super.onDestroy()
    }

    private object NativeBridge {
        init { System.loadLibrary("nsunr_native") }
        external fun startRuntime(rootPath: String, gamePath: String): Int
        external fun stopRuntime()
    }

    private companion object {
        const val REQUEST_GAME_FOLDER = 4102
        const val REQUEST_RUNTIME_PAYLOAD = 4103
    }
}

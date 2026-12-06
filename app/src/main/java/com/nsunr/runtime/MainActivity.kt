package com.nsunr.runtime

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var surface: SurfaceView
    private lateinit var installer: RuntimeInstaller
    @Volatile private var runtimeReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = 5894 or 1024 or 512 or 4096
        installer = RuntimeInstaller(this)
        surface = SurfaceView(this).also { it.holder.addCallback(this) }
        val hud = TouchHudOverlayView(this)
        status = TextView(this).apply {
            text = "Memeriksa payload runtime"
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0x99000000.toInt())
            gravity = Gravity.CENTER
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        root.addView(hud, FrameLayout.LayoutParams(-1, -1))
        val panel = FrameLayout(this).apply { setBackgroundColor(0xCC101010.toInt()) }
        panel.addView(status, FrameLayout.LayoutParams(-1, 92, Gravity.CENTER))
        panel.addView(progress, FrameLayout.LayoutParams(-1, 12, Gravity.BOTTOM))
        root.addView(panel, FrameLayout.LayoutParams(-1, 104, Gravity.TOP))
        setContentView(root)

        thread(name = "runtime-installer") {
            try {
                val installed = installer.installIfNeeded { update ->
                    runOnUiThread {
                        status.text = update.status
                        if (update.percent >= 0) {
                            progress.isIndeterminate = false
                            progress.progress = update.percent
                        }
                    }
                }
                runtimeReady = installed
                runOnUiThread {
                    status.text = if (installed) {
                        "Payload tersedia; kompatibilitas binary belum tervalidasi di perangkat"
                    } else {
                        "APK shell siap. Runtime ARM64 belum dipaketkan; game belum dapat dijalankan."
                    }
                    progress.visibility = if (installed) android.view.View.VISIBLE else android.view.View.GONE
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Instalasi payload gagal: ${e.message}" }
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = updateBridge(holder.surface)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = updateBridge(holder.surface)
    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    private fun updateBridge(surface: Surface) {
        val result = DisplayAudioBridge(File(filesDir, "rootfs")).inspect(surface)
        if (runtimeReady) status.text = result.detail
    }

    override fun onPause() {
        NativeBridge.stopRuntime()
        super.onPause()
    }

    override fun onDestroy() {
        NativeBridge.stopRuntime()
        super.onDestroy()
    }

    private object NativeBridge {
        init { System.loadLibrary("nsunr_native") }
        external fun startRuntime(rootPath: String, gamePath: String): Int
        external fun stopRuntime()
    }
}

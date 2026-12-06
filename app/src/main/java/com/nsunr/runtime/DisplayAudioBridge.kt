package com.nsunr.runtime

import android.view.Surface
import java.io.File

class DisplayAudioBridge(private val root: File) {
    data class Status(val displayReady: Boolean, val audioReady: Boolean, val detail: String)
    fun inspect(surface: Surface?): Status {
        val xServer = File(root, "bin/Xvfb")
        val pulse = File(root, "bin/pulseaudio")
        val surfaceReady = surface?.isValid == true
        val audioReady = pulse.isFile && pulse.canExecute()
        val displayReady = surfaceReady && xServer.isFile
        val detail = when {
            !surfaceReady -> "Surface Android belum tersedia"
            !xServer.isFile -> "X server belum tersedia; SurfaceView bukan server X11"
            !audioReady -> "PulseAudio ARM64 belum tersedia"
            else -> "Komponen ditemukan; jalur rendering dan audio belum divalidasi"
        }
        return Status(displayReady, audioReady, detail)
    }
}

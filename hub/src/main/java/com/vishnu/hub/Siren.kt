package com.vishnu.hub

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Unchi awaaz ka siren (alarm stream, volume full). 10 minute baad apne aap band (safety). */
class Siren(private val context: Context) {
    @Volatile private var thread: Thread? = null
    val isOn: Boolean get() = thread?.isAlive == true

    @Synchronized
    fun start() {
        if (isOn) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) } catch (_: Exception) {}
        val t = Thread {
            val rate = 22050
            val buf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(buf, rate))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            try {
                track.play()
                val chunk = ShortArray(rate) // 1 second wail 650..1500 Hz
                var phase = 0.0
                val end = System.currentTimeMillis() + 10 * 60_000L
                while (!Thread.currentThread().isInterrupted && System.currentTimeMillis() < end) {
                    for (i in chunk.indices) {
                        val x = i / rate.toDouble()
                        val tri = if (x < 0.5) x * 2 else (1 - x) * 2
                        val f = 650 + 850 * tri
                        phase += 2 * PI * f / rate
                        chunk[i] = (sin(phase) * 32000).toInt().toShort()
                    }
                    track.write(chunk, 0, chunk.size)
                }
            } catch (_: Exception) {
            } finally {
                try { track.pause(); track.flush() } catch (_: Exception) {}
                track.release()
            }
        }
        t.isDaemon = true
        t.start()
        thread = t
    }

    @Synchronized
    fun stop() {
        thread?.interrupt()
        thread = null
    }
}

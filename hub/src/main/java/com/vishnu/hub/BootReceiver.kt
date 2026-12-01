package com.vishnu.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Phone restart / app update ke baad Hub khud shuru (agar user ne pehle Hub chalaya tha). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val cfg = HubConfig(c)
        if (cfg.autoStart) try { HubService.start(c) } catch (_: Exception) {}
    }
}

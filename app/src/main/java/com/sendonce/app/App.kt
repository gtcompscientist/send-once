package com.sendonce.app

import android.app.Application
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        thread(name = "startup-sweep") { Outbox.sweep(this) }
    }
}

package com.personal.nova

import android.app.Application
import com.personal.nova.core.Store
import com.personal.nova.phone.Reminders
import com.personal.nova.voice.Assistant

class NovaApp : Application() {
    val store by lazy { Store(this) }
    val assistant by lazy { Assistant(this, store) }

    override fun onCreate() {
        super.onCreate()
        Reminders.createChannels(this)
    }
}

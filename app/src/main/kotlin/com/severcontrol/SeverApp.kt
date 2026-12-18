package com.severcontrol

import android.app.Application
import com.severcontrol.net.Pins
import com.severcontrol.net.PrefsPinStore

class SeverApp : Application() {
    override fun onCreate() { super.onCreate(); Pins.store = PrefsPinStore(this) }
}

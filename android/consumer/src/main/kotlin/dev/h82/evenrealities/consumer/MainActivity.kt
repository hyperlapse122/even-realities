package dev.h82.evenrealities.consumer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import dev.h82.evenrealities.bindings.CompanionSession

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = CompanionSession()
        try {
            val snapshot = session.snapshot()
            setContentView(TextView(this).apply { text = "SDK loaded: ${snapshot.links.size} device roles"; textSize = 24f })
        } finally { session.shutdown(); session.close() }
    }
}

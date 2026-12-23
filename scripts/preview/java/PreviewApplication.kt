package dev.autohealth.app

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Only compiled by preview.gradle. No account or password is embedded in the APK. */
class PreviewApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val ticket = filesDir.resolve("preview-login")
        if (!ticket.exists()) return
        CoroutineScope(Dispatchers.IO).launch {
            val password = ticket.readText().trim()
            ticket.delete()
            val api = HealthRepository.get(this@PreviewApplication).api
            val account = api.account.first()
            if (!account.loggedIn && password.isNotEmpty()) {
                runCatching { api.login("https://127.0.0.1:18443", "demo", password) }
            }
        }
    }
}

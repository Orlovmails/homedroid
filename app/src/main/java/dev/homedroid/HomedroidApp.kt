package dev.homedroid

import android.app.Application
import android.os.Build
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/** Process-wide setup that must run before any component (activity, service, receiver) starts. */
class HomedroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT < LegacyTrustCore.NEEDED_BELOW_SDK) installBundledRoots()
    }

    /** See [LegacyTrustCore]: old system stores lack the roots many download hosts use. */
    private fun installBundledRoots() {
        try {
            val ctx = assets.open("cacert.pem").use { pem ->
                LegacyTrustCore.context(pem) { android.util.Log.w("Homedroid", "bundled CA roots rejected a chain too", it) }
            }
            SSLContext.setDefault(ctx)
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.socketFactory)
            android.util.Log.i("Homedroid", "bundled CA roots installed")
        } catch (e: Exception) {
            android.util.Log.w("Homedroid", "bundled CA roots not installed", e)
        }
    }
}

package com.severcontrol.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager

class ApiException(val code: Int, msg: String) : IOException("HTTP $code: $msg")

object Http {
    fun client(trustAll: Boolean, connectSeconds: Long = 4): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(connectSeconds, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
        if (trustAll) {
            // Self-signed servers: pin each host:port's certificate on first use instead of trusting anything.
            val store = Pins.store ?: throw IllegalStateException("Certificate pin store not initialised")
            val tm = PinningTrustManager(store)
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), SecureRandom()) }
            b.sslSocketFactory(ctx.socketFactory, tm).hostnameVerifier { _, _ -> true }   // identity is the pinned certificate
        }
        return b.build()
    }

    /** Executes a request; connection-level failures become [ConnectionFailure] so failover moves on. */
    suspend fun exec(c: OkHttpClient, req: Request): String = withContext(Dispatchers.IO) {
        try {
            c.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiException(r.code, body.take(300).ifBlank { r.message })
                body
            }
        } catch (e: ApiException) { throw e
        } catch (e: IOException) { throw ConnectionFailure(e.message ?: "connection failed", e) }
    }

    val JSON = "application/json".toMediaType()
    fun jsonBody(o: JSONObject) = o.toString().toRequestBody(JSON)
}

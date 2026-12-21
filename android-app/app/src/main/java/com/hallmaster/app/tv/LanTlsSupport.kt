package com.hallmaster.app.tv

import android.annotation.SuppressLint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.hallmaster.app.diagnostics.DebugLogger
import okhttp3.OkHttpClient
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Local LAN TLS helper trusting self-signed certificates emitted by Smart TVs
 * (LG webOS :3001, Samsung Tizen :8002, Android TV :6466/:6467, VIDAA :36669).
 * Also provisions a persistent self-signed X.509 client certificate in AndroidKeyStore
 * for Android TV Remote Protocol v2 mutual TLS authentication.
 */
object LanTlsSupport {
    private const val ANDROID_TV_CERT_ALIAS = "hallmaster_androidtv_client_v2"

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    val trustAllManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    val trustAllHostnameVerifier = HostnameVerifier { _, _ -> true }

    fun createTrustAllSslContext(): SSLContext {
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
    }

    fun createTrustAllSocketFactory(): SSLSocketFactory = createTrustAllSslContext().socketFactory

    fun createLanOkHttpClient(connectTimeoutSec: Long = 4, readTimeoutSec: Long = 10): OkHttpClient {
        return OkHttpClient.Builder()
            .sslSocketFactory(createTrustAllSocketFactory(), trustAllManager)
            .hostnameVerifier(trustAllHostnameVerifier)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Ensures a persistent RSA-2048 self-signed client certificate exists in AndroidKeyStore
     * and returns an SSLContext configured with both that client KeyManager and LAN trust-all TrustManager.
     */
    fun createAndroidTvMutualTlsContext(): Pair<SSLContext, X509Certificate?> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ANDROID_TV_CERT_ALIAS)) {
            generateAndroidTvClientCert()
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, null)
        }
        val ctx = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
        val cert = runCatching { ks.getCertificate(ANDROID_TV_CERT_ALIAS) as? X509Certificate }.getOrNull()
        return ctx to cert
    }

    private fun generateAndroidTvClientCert() {
        try {
            val start = Calendar.getInstance()
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 25) }
            val spec = KeyGenParameterSpec.Builder(
                ANDROID_TV_CERT_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=HallMaster-AndroidTV-Controller, O=HallMaster"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotBefore(Date(start.timeInMillis - 86_400_000L))
                .setCertificateNotAfter(end.time)
                .setDigests(
                    KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,
                    KeyProperties.DIGEST_SHA512,
                    KeyProperties.DIGEST_NONE
                )
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build()

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            kpg.initialize(spec)
            kpg.generateKeyPair()
            DebugLogger.info("LanTls", "تم توليد وحفظ شهادة العميل الدائمة لـ Android TV في AndroidKeyStore")
        } catch (e: Exception) {
            DebugLogger.error("LanTls", "فشل توليد شهادة AndroidKeyStore لـ Android TV", e)
        }
    }
}

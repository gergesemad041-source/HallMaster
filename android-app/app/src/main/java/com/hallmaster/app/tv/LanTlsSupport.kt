package com.hallmaster.app.tv

import android.annotation.SuppressLint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.discovery.LocalNetworkInterfaces
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

object LanTlsSupport {
    private const val ANDROID_TV_CERT_ALIAS = "hallmaster_androidtv_client_v2"
    private val trackedLanClients = CopyOnWriteArrayList<OkHttpClient>()

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    val trustAllManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    val trustAllHostnameVerifier = HostnameVerifier { _, _ -> true }

    /**
     * Direct IPv4 resolver that bypasses Android system DNS for numeric IP addresses.
     * Guarantees zero DNS stalls or failures on 100% offline Mobile Hotspots.
     */
    val directIpv4Dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val bytes = parseLiteralIpv4(hostname)
            if (bytes != null) {
                return listOf(InetAddress.getByAddress(hostname, bytes))
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    private fun parseLiteralIpv4(host: String): ByteArray? {
        val parts = host.trim().split(".")
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    /**
     * Evicts idle/stale sockets across all LAN OkHttpClients when switching Wi-Fi / Hotspot / Data.
     */
    fun evictAllLanPools() {
        for (c in trackedLanClients) {
            runCatching { c.connectionPool.evictAll() }
        }
    }

    /**
     * Formats a network exception including its root cause (e.g. EHOSTUNREACH / ENETUNREACH / ECONNREFUSED).
     */
    fun formatNetworkError(t: Throwable): String {
        val primary = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        val cause = t.cause?.message?.takeIf { it.isNotBlank() && it != primary }
        return if (cause != null) "$primary ($cause)" else primary
    }

    /**
     * Binds [socket] to the matching local Wi-Fi / Mobile Hotspot interface when connecting
     * to a private LAN address so offline Hotspots work reliably even when Mobile Data toggles.
     */
    fun bindToLocalLanIfApplicable(socket: Socket, targetIp: String) {
        if (socket.isBound) return
        val localAddr = LocalNetworkInterfaces.findLocalAddressForTarget(targetIp) ?: return
        runCatching { socket.bind(InetSocketAddress(localAddr, 0)) }
    }

    private class LanBoundSocket : Socket() {
        override fun connect(endpoint: SocketAddress?) {
            bindIfLan(endpoint)
            super.connect(endpoint)
        }

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            bindIfLan(endpoint)
            super.connect(endpoint, timeout)
        }

        private fun bindIfLan(endpoint: SocketAddress?) {
            if (isBound) return
            val isa = endpoint as? InetSocketAddress ?: return
            val targetIp = isa.address?.hostAddress ?: isa.hostString ?: return
            bindToLocalLanIfApplicable(this, targetIp)
        }
    }

    val lanBoundSocketFactory: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = LanBoundSocket()

        override fun createSocket(host: String, port: Int): Socket =
            LanBoundSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            Socket(host, port, localHost, localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket =
            LanBoundSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            Socket(address, port, localAddress, localPort)
    }

    fun createTrustAllSslContext(): SSLContext {
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
    }

    fun createTrustAllSocketFactory(): SSLSocketFactory = createTrustAllSslContext().socketFactory

    fun createLanOkHttpClient(connectTimeoutSec: Long = 4, readTimeoutSec: Long = 10): OkHttpClient {
        val built = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(directIpv4Dns)
            .socketFactory(lanBoundSocketFactory)
            .sslSocketFactory(createTrustAllSocketFactory(), trustAllManager)
            .hostnameVerifier(trustAllHostnameVerifier)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        trackedLanClients.add(built)
        return built
    }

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

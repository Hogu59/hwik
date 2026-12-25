package io.github.hogu59.hwik.net

import okhttp3.OkHttpClient
import okhttp3.tls.HeldCertificate
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSession
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * 기기 사이의 상호 TLS.
 *
 * 인증서가 모두 자체 서명이라 인증 기관 대신 지문으로 상대를 확인한다.
 */
internal class Tls(private val identity: Identity) {

    /** [expected] 지문을 가진 기기와만 통신한다. null은 상대를 아직 모르는 탐색에만 쓴다. */
    fun client(base: OkHttpClient, expected: String?): OkHttpClient {
        val trustManager = PeerTrustManager(expected)
        return base.newBuilder()
            .sslSocketFactory(context(trustManager).socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    fun listen(port: Int): SSLServerSocket {
        val socket = context(PeerTrustManager(expected = null)).serverSocketFactory.createServerSocket() as SSLServerSocket
        try {
            socket.reuseAddress = true
            socket.wantClientAuth = true
            socket.bind(InetSocketAddress(IPV4_ANY, port))
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    private fun context(trustManager: X509TrustManager): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(arrayOf(IdentityKeyManager(identity.held)), arrayOf(trustManager), null)
        }
}

internal fun SSLSession.peerFingerprint(): String? = try {
    (peerCertificates.first() as X509Certificate).fingerprint()
} catch (e: SSLPeerUnverifiedException) {
    null
}

private class PeerTrustManager(private val expected: String?) : X509ExtendedTrustManager() {
    private fun check(chain: Array<out X509Certificate>) {
        val certificate = chain.first()
        try {
            certificate.checkValidity()
            certificate.verify(certificate.publicKey)
        } catch (e: GeneralSecurityException) {
            throw CertificateException("올바르지 않은 기기 인증서", e)
        }
        if (expected != null && certificate.fingerprint() != expected) {
            throw CertificateException("기기 인증서의 지문이 다름")
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = check(chain)
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) = check(chain)
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) = check(chain)
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * 상대가 어떤 발급자를 요구하든 항상 이 기기의 인증서를 낸다.
 *
 * LocalSend 서버는 자기 인증서의 이름을 발급자 힌트로 보낸다. 기본 KeyManager는 발급자가 다르다고 보고
 * 인증서를 내지 않는데, LocalSend는 클라이언트 인증서가 없으면 연결을 끊는다.
 */
private class IdentityKeyManager(private val held: HeldCertificate) : X509ExtendedKeyManager() {
    private val algorithm = held.keyPair.private.algorithm

    private fun alias(keyTypes: Array<out String>?): String? =
        ALIAS.takeIf { keyTypes == null || algorithm in keyTypes }

    override fun chooseClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias(keyTypes)
    override fun chooseEngineClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias(keyTypes)
    override fun chooseServerAlias(keyType: String, issuers: Array<out Principal>?, socket: Socket?) = alias(arrayOf(keyType))
    override fun chooseEngineServerAlias(keyType: String, issuers: Array<out Principal>?, engine: SSLEngine?) = alias(arrayOf(keyType))
    override fun getClientAliases(keyType: String, issuers: Array<out Principal>?): Array<String> = arrayOf(ALIAS)
    override fun getServerAliases(keyType: String, issuers: Array<out Principal>?): Array<String> = arrayOf(ALIAS)
    override fun getCertificateChain(alias: String): Array<X509Certificate> = arrayOf(held.certificate)
    override fun getPrivateKey(alias: String): PrivateKey = held.keyPair.private

    private companion object {
        const val ALIAS = "device"
    }
}

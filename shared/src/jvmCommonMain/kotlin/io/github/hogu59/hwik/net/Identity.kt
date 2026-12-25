package io.github.hogu59.hwik.net

import okhttp3.tls.HeldCertificate
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.Instant

/** 이 기기의 신원. 자체 서명 인증서의 SHA-256 지문이 곧 기기 ID다. */
internal class Identity private constructor(val held: HeldCertificate) {
    val fingerprint: String = held.certificate.fingerprint()

    companion object {
        // 기기 ID가 바뀌면 상대의 즐겨찾기가 풀리므로 사실상 만료되지 않게 한다.
        private val NOT_BEFORE = Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()
        private val NOT_AFTER = Instant.parse("2120-01-01T00:00:00Z").toEpochMilli()

        fun loadOrCreate(file: File): Identity {
            if (file.exists()) return Identity(HeldCertificate.decode(file.readText()))
            val held = HeldCertificate.Builder()
                .rsa2048()
                .commonName("Hwik")
                .validityInterval(NOT_BEFORE, NOT_AFTER)
                .build()
            file.writePrivately(held.certificatePem() + held.privateKeyPkcs8Pem())
            return Identity(held)
        }
    }
}

internal fun X509Certificate.fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).toUpperHex()

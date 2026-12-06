package com.example.screen_cast

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.security.auth.x500.X500Principal

/** سياق TLS لـ FTPS: بيستخدم نفس الشهادة الذاتية بتاعة HTTPS (محفوظة في Android Keystore). */
object FtpTls {
    private const val ALIAS = "screencast_tls"

    @Volatile
    private var ctx: SSLContext? = null

    @Synchronized
    @android.annotation.TargetApi(23)
    fun context(): SSLContext {
        ctx?.let { return it }
        if (Build.VERSION.SDK_INT < 23) throw IllegalStateException("FTPS محتاج أندرويد 6 أو أحدث")
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (!ks.containsAlias(ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or
                    KeyProperties.PURPOSE_DECRYPT or KeyProperties.PURPOSE_ENCRYPT
            )
                .setKeySize(2048)
                .setDigests(
                    KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512
                )
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=Screen Cast, O=Screen Cast"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotBefore(Date(System.currentTimeMillis() - 24L * 3600 * 1000))
                .setCertificateNotAfter(Date(System.currentTimeMillis() + 3650L * 24 * 3600 * 1000))
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, null)
        val c = SSLContext.getInstance("TLS")
        c.init(kmf.keyManagers, null, null)
        ctx = c
        return c
    }
}

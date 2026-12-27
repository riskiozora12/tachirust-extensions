package eu.kanade.tachiyomi.multisrc.hostlock

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.MessageDigest

/**
 * Host lock (owner order 27 Dec 2026): these extensions only run inside
 * the owner's own app. Both the host package name AND its signing
 * certificate SHA-256 must match, so renaming another app's package to
 * ours is not enough -- its signature still differs. The certificate
 * hash is public information (extracted from the released APK).
 *
 * The host is reached through Injekt.get<Application>() -- the binding
 * every Tachiyomi-family host registers (the canonical keiyoushi
 * pattern). Asking for Context instead made every extension show
 * "Tidak dimuat" on the owner's phone on 27 Dec 2026, because the
 * shipped host build does not guarantee a Context binding.
 * Certificates are collected from every path Android offers (history,
 * contents signers, legacy signatures) so one empty branch cannot
 * reject the real host.
 */
object HostLock {
    private const val HOST_PACKAGE = "eu.kanade.tachiyomi.sy.rust"
    private const val HOST_CERT_SHA256 =
        "ad707eed22c42bd2fe9c24c42a287478acc974fc25ca9304336c05435919aa91"

    fun verify() {
        val context: Context = Injekt.get<Application>()
        if (context.packageName != HOST_PACKAGE) {
            throw IllegalStateException("Extension ini hanya untuk TachiRust")
        }
        val certs = signingCerts(context)
        val ok = certs.any { sha256Hex(it) == HOST_CERT_SHA256 }
        if (!ok) {
            throw IllegalStateException("Extension ini hanya untuk TachiRust")
        }
    }

    private fun signingCerts(context: Context): List<ByteArray> {
        val pm = context.packageManager
        val certs = mutableListOf<ByteArray>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
            val signing = info.signingInfo
            if (signing != null) {
                signing.signingCertificateHistory?.forEach { certs += it.toByteArray() }
                signing.apkContentsSigners?.forEach { certs += it.toByteArray() }
            }
        }
        if (certs.isEmpty()) {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES,
            )
            @Suppress("DEPRECATION")
            info.signatures?.forEach { certs += it.toByteArray() }
        }
        return certs
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

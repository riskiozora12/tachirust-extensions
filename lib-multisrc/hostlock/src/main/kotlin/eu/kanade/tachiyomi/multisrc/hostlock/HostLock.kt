package eu.kanade.tachiyomi.multisrc.hostlock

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
 */
object HostLock {
    private const val HOST_PACKAGE = "eu.kanade.tachiyomi.sy.rust"
    private const val HOST_CERT_SHA256 =
        "ad707eed22c42bd2fe9c24c42a287478acc974fc25ca9304336c05435919aa91"

    fun verify() {
        val context = Injekt.get<Context>()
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
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
            val signing = info.signingInfo ?: return emptyList()
            val signatures = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            signatures?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES,
            )
            @Suppress("DEPRECATION")
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

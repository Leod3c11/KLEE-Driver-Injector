package dev.klee.driverinjector.patcher

import android.util.Base64
import com.android.apksig.ApkVerifier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

data class OriginalSignatureInfo(
    val certsBase64: List<String>,
    val sha256: String,
    val subject: String,
    val scheme: String
) {
    fun toJsonString(packageName: String = ""): String = JSONObject().apply {
        if (packageName.isNotBlank()) put("packageName", packageName)
        put("sha256", sha256)
        put("subject", subject)
        put("scheme", scheme)
        put("certs", JSONArray(certsBase64))
    }.toString()

    companion object {
        fun fromJsonString(raw: String?): OriginalSignatureInfo? {
            if (raw.isNullOrBlank()) return null
            return try {
                val obj = JSONObject(raw)
                val arr = obj.optJSONArray("certs") ?: return null
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
                if (list.isEmpty()) return null
                OriginalSignatureInfo(
                    certsBase64 = list,
                    sha256 = obj.optString("sha256", ""),
                    subject = obj.optString("subject", ""),
                    scheme = obj.optString("scheme", "saved")
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

object OriginalSignatureExtractor {

    const val EMBEDDED_SIG_PATH = "assets/klee_adrenotools/orig_sig.json"

    fun sha256Colon(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    /**
     * Extracts the true original developer X.509 signing certificate(s) from [apkFile].
     * - If the APK was already patched by KLEE and contains `assets/klee_adrenotools/orig_sig.json`,
     *   returns that preserved original signature so re-patching never overwrites it with KLEE's cert.
     * - Otherwise reads the APK's v3.1/v3/v2/v1 signer certificates via apksig `ApkVerifier`.
     * - Rejects KLEE's own signing certificate so we never store our own key as "original".
     */
    fun extractOriginalSignature(
        apkFile: File,
        fallbackSaved: OriginalSignatureInfo? = null
    ): OriginalSignatureInfo? {
        if (!apkFile.isFile) return fallbackSaved

        // 1. Check if this APK already preserves a true original signature
        val embedded = readEmbeddedSignature(apkFile)
        if (embedded != null) return embedded

        // 2. Inspect APK signature via apksig ApkVerifier
        val kleeSha = ApkSignerUtil.kleeCertSha256()
        val extracted = runCatching {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(21)
                .setMaxCheckedPlatformVersion(35)
                .build()
                .verify()

            val certs: List<X509Certificate> = result.signerCertificates ?: emptyList()
            if (certs.isEmpty()) return@runCatching null

            val firstSha = sha256Colon(certs.first().encoded)
            if (kleeSha != null && firstSha.equals(kleeSha, ignoreCase = true)) {
                return@runCatching null
            }

            val scheme = when {
                result.isVerifiedUsingV31Scheme -> "v3.1"
                result.isVerifiedUsingV3Scheme -> "v3"
                result.isVerifiedUsingV2Scheme -> "v2"
                result.isVerifiedUsingV1Scheme -> "v1"
                else -> "apk"
            }

            OriginalSignatureInfo(
                certsBase64 = certs.map { Base64.encodeToString(it.encoded, Base64.NO_WRAP) },
                sha256 = firstSha,
                subject = certs.first().subjectX500Principal?.name ?: "",
                scheme = scheme
            )
        }.getOrNull()

        return extracted ?: fallbackSaved
    }

    private fun readEmbeddedSignature(apkFile: File): OriginalSignatureInfo? = runCatching {
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry(EMBEDDED_SIG_PATH) ?: return@use null
            val raw = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            OriginalSignatureInfo.fromJsonString(raw)
        }
    }.getOrNull()
}

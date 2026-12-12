package uk.samfox.fiestaprobe

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Who signed what. Android only lets an app replace or act as a system app if it is signed with the
 * same key. APKs only contain the PUBLIC certificate, so a private key can never be "grabbed" from
 * another app. What we CAN do is spot apps signed with keys that are already public (Google's AOSP
 * test keys): those can be replaced/extended by us, exactly like on the MG4.
 */
object Keys {
    /** SHA-256 of the public AOSP test certificates (build/target/product/security). Private halves are public too. */
    val PUBLIC = mapOf(
        "C8A2E9BCCF597C2FB6DC66BEE293FC13F2FC47EC77BC6B2B0D52C11F51192AB8" to "AOSP platform (public) - same as your MG4",
        "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC" to "AOSP testkey (public)",
        "28BBFE4A7B97E74681DC55C2FBB6CCB8D6C74963733F6AF6AE74D8C3A6E879FD" to "AOSP shared (public)",
        "465983F7791F2ABEB43EA2CBDC7F21A8260B72BC08A55C839FC1A43BC741A81E" to "AOSP media (public)",
        "E1DBADCE60DC080D15B58A014B0DCF9400E24DE23FA00B287A5A982BFEBDA2EE" to "AOSP networkstack (public)",
        "A6CCC500FF0E7421200EB66A7FE174EF1B00E52CA91727070CBEDF061FF76C35" to "AOSP bluetooth (public)",
        "FAE9122A8721D6E2A196D2224DFFCF773C9127E2BB956CBDDB40B009192FFDFD" to "AOSP nfc (public)",
        "ABF21F9E2AF1D881CC673FDDCEFA6ED9C269A437BD64B279CF45844CFD589126" to "AOSP sdk_sandbox (public)",
    )

    fun certs(ctx: Context, pkg: String): List<String> = runCatching {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            if (si == null) emptyArray() else if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        (sigs ?: emptyArray()).map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02X".format(it) } }
    }.getOrDefault(emptyList())

    data class Scan(val platformCert: String?, val platformName: String, val matches: Boolean, val text: String)

    /** Groups every app by signing key and explains what each group means for us. */
    fun scan(ctx: Context): Scan {
        val pm = ctx.packageManager
        val platform = certs(ctx, "android").firstOrNull()
        val mine = certs(ctx, ctx.packageName).firstOrNull()
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (pi in pm.getInstalledPackages(0)) for (c in certs(ctx, pi.packageName).take(1)) groups.getOrPut(c) { ArrayList() }.add(pi.packageName)
        val pName = platform?.let { PUBLIC[it] } ?: "vendor's private key"
        val matches = platform != null && platform == mine
        val text = buildString {
            appendLine("Platform key (signs Android itself): ${platform ?: "?"}  = $pName")
            appendLine("This toolkit is signed with:          ${mine ?: "?"}  = ${mine?.let { PUBLIC[it] } ?: "?"}")
            appendLine(if (matches) ">>> MATCH: this unit's system uses the public AOSP platform key. We have system-level control (like the MG4)."
                else ">>> NO MATCH: the system uses its own key. Private keys can't be taken from other apps (APKs only hold the public half).")
            appendLine()
            appendLine("Apps grouped by signing key (${groups.size} keys):")
            for ((c, pkgs) in groups.entries.sortedByDescending { it.value.size }) {
                val tag = PUBLIC[c]?.let { "PUBLIC KEY - $it - we can sign replacements for these" } ?: if (c == platform) "platform (private)" else "private"
                appendLine()
                appendLine("${c.take(16)}…  ${pkgs.size} app(s)  [$tag]")
                pkgs.sorted().forEach { appendLine("   $it") }
            }
        }
        return Scan(platform, pName, matches, text)
    }
}

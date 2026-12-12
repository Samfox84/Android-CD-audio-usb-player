package uk.samfox.fiestaprobe

/**
 * Rules for spotting apps that phone home or waste memory on Chinese head units, from what owners
 * found on XDA/4PDA and from security write-ups (e.g. Kaspersky Aug 2026: malware arriving through
 * built-in updaters such as com.tw.core; a Reddit teardown: always-on voice assistant, Baidu location,
 * reinstaller scripts for QQMusic/Ximalaya/app stores).
 *
 * These are SUGGESTIONS shown with a reason. Nothing is changed unless you choose it.
 * Things the car needs (CAN box/MCU, radio, Bluetooth, CarPlay/ZLink, settings, launcher) are protected.
 */
object Bloat {
    data class Hit(val reason: String, val risk: String)

    /** Package-name starts that are never suggested. */
    private val keepPrefixes = listOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.phone", "com.android.bluetooth",
        "com.android.providers", "com.android.shell", "com.android.packageinstaller", "com.android.permissioncontroller",
        "com.android.inputmethod", "com.android.webview", "com.google.android.webview", "com.android.externalstorage",
        "com.android.documentsui", "com.android.networkstack", "com.android.wifi", "com.android.server",
        "com.android.location.fused", "com.android.keychain", "com.android.vpndialogs", "com.android.se",
        "com.android.launcher", "uk.samfox", "com.zjinnova",
    )
    /** Words that mark something the car needs (matched against each part of the package name). */
    private val keepWords = listOf("zlink", "carplay", "carlink", "autokit", "canbus", "canbox", "mcu", "radio", "bluetooth",
        "factory", "settings", "launcher", "systemui", "inputmethod", "keyboard", "audio", "sound", "camera", "reverse",
        "avm", "steer", "swc", "boot", "btphone", "dialer", "phone", "media", "music", "video", "gallery", "filemanager",
        "input", "carsetting", "carinfo", "carservice", "vehicle")

    private val rules = listOf(
        Regex("com\\.tw\\.core|twcore|jarservice|zhima") to Hit("background updater that can install apps silently (Kaspersky 2026 malware route)", "HIGH"),
        Regex("adups|fota|redstone|rsfota|\\.ota|otaupdate|systemupdate|\\.updater|updateservice") to Hit("over-the-air updater: phones home, can push new software", "HIGH"),
        Regex("baidu|bdmap|bdlocation") to Hit("Baidu services: location/analytics to China", "HIGH"),
        Regex("tencent|\\.qq\\.|qqmusic|wechat|weixin") to Hit("Tencent/QQ app (China-market)", "MED"),
        Regex("ximalaya|kugou|kuwo|netease|xiami|iqiyi|youku|douyin|bilibili|kwai") to Hit("China-market media app", "MED"),
        Regex("amap|autonavi|gaode|careland|kailide") to Hit("Chinese maps/navigation (location to China)", "MED"),
        Regex("iflytek|aispeech|unisound|voiceassist|\\.voice|txz|speech") to Hit("voice assistant: always listening, heavy on CPU", "MED"),
        Regex("appstore|appmarket|\\.market|ucweb|uc\\.browser") to Hit("app store / installer", "MED"),
        Regex("umeng|bugly|jpush|getui|igexin|mipush|analytics|statistics|tracker") to Hit("analytics/push service (tracking)", "MED"),
        Regex("callrecord|recorder") to Hit("call/voice recorder", "MED"),
        Regex("weather") to Hit("weather widget (uses internet in background)", "LOW"),
        Regex("adobe|wps|office|acrobat|browser") to Hit("not needed in a car", "LOW"),
        Regex("(^|\\.)cn\\.") to Hit("China-registered package name", "LOW"),
        Regex("dvr|tpms|obd|dab") to Hit("feature you may not use (DVR/TPMS/OBD/DAB) - check first", "LOW"),
    )

    private fun prefixKept(p: String) = keepPrefixes.any { p == it || p.startsWith("$it.") }
    private fun wordKept(p: String) = p.split('.').any { part -> keepWords.any { part.contains(it) } }

    /** True for things the car needs: never suggested, and the bulk actions skip them. */
    fun protectedApp(pkg: String): Boolean {
        val p = pkg.lowercase()
        return prefixKept(p) || (wordKept(p) && check(pkg, "") == null)
    }

    fun check(pkg: String, label: String): Hit? {
        val p = pkg.lowercase()
        if (prefixKept(p)) return null
        val hit = rules.firstOrNull { it.first.containsMatchIn("$p ${label.lowercase()}") }?.second ?: return null
        if (wordKept(p)) {
            // Looks car-related too (e.g. a Chinese music app): only suggest the clearly risky ones, with a warning
            if (hit.risk == "LOW") return null
            return Hit(hit.reason + " — but its name looks car-related, check before changing", hit.risk)
        }
        return hit
    }
}

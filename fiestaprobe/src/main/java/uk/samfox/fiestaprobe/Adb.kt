package uk.samfox.fiestaprobe

import android.content.Context
import android.provider.Settings

/** Switching on ADB (the developer connection) over WiFi and, if the hardware allows, over USB. */
object Adb {
    fun wifiOn(ctx: Context) {
        Vlog.info("Route 1: set the ADB WiFi port property (works if the unit lets this app set it)")
        Priv.setProp("service.adb.tcp.port", "5555")
        Priv.setProp("persist.adb.tcp.port", "5555")
        Vlog.info("Route 2: restart ADB so it reads the port (needs WRITE_SECURE_SETTINGS = platform key)")
        restartAdb(ctx)
        Vlog.info("Route 3: shell 'setprop' (the system user is allowed on some builds)")
        Priv.tryCmd("setprop", "setprop service.adb.tcp.port 5555")
        if (Priv.suPath != null) {
            Vlog.info("Route 4: root")
            Priv.su("setprop service.adb.tcp.port 5555; setprop persist.adb.tcp.port 5555; stop adbd; start adbd")?.let {
                if (it.ok) Vlog.ok("root: adbd restarted on 5555") else Vlog.fail("root: ${it.out.trim()}")
            }
        } else Vlog.info("Route 4: no root on this unit, skipped")
        Thread.sleep(3000)
        if (Net.portOpen(5555)) Vlog.ok(">>> ADB over WiFi is ON. On the server: adb connect ${Facts.ip().substringBefore(' ')}:5555")
        else Vlog.fail(">>> port 5555 still closed. Copy the log to the server and send it to Claude.")
    }

    fun restartAdb(ctx: Context) {
        val r = runCatching {
            Settings.Global.putInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 0)
            Thread.sleep(1500)
            Settings.Global.putInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 1)
        }
        if (r.isSuccess) Vlog.ok("adb_enabled toggled 0 -> 1 (adbd restarted)") else Vlog.fail("adb_enabled: ${Vlog.why(r.exceptionOrNull()!!)}")
    }

    /** Flips the unit's USB socket into "device" mode so a computer can see it. Allwinner keeps this in /sys. */
    fun usbDeviceMode(ctx: Context) {
        Vlog.info("Setting USB config to 'adb' (and 'mtp,adb')")
        Priv.setProp("persist.sys.usb.config", "mtp,adb")
        Priv.setProp("sys.usb.config", "mtp,adb")
        restartAdb(ctx)
        val candidates = listOf("/sys/devices/platform/soc/usbc0/usb_device", "/sys/devices/platform/soc/usbc0/otg_role",
            "/sys/devices/platform/soc@3000000/usbc0/usb_device", "/sys/class/sunxi_usb/usb_device")
        var any = false
        for (c in candidates) {
            if (!java.io.File(c).exists()) { Vlog.info("$c - not on this unit"); continue }
            any = true
            Vlog.info("$c exists (Allwinner USB role switch)")
            if (c.endsWith("otg_role")) Priv.writeSys(c, "device") else Priv.writeSys(c, "1")
        }
        if (!any) Vlog.warn("no Allwinner USB role switch found in /sys - the report's usb.txt lists what exists")
        Vlog.info("Now plug the USB cable into the computer and run: adb devices")
    }

    fun usbHostMode() {
        listOf("/sys/devices/platform/soc/usbc0/usb_host", "/sys/devices/platform/soc@3000000/usbc0/usb_host").firstOrNull { java.io.File(it).exists() }
            ?.let { Priv.writeSys(it, "1") } ?: Vlog.warn("no USB host switch found")
    }
}

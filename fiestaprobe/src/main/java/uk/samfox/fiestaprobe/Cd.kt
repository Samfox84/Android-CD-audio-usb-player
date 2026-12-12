package uk.samfox.fiestaprobe

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** USB tools: list devices, spin a CD drive down/up or eject it, and try to switch a USB device off. */
object Cd {
    fun drives(ctx: Context): List<UsbDevice> {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        return um.deviceList.values.filter { d -> (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE } }
    }

    /** Sends SCSI START STOP UNIT. what: 0 = spin down, 1 = spin up, 2 = eject. */
    fun startStop(ctx: Context, d: UsbDevice, what: Int) {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val label = when (what) { 0 -> "spin down"; 1 -> "spin up"; else -> "eject" }
        Vlog.step("CD $label: ${d.productName ?: d.deviceName}")
        if (!um.hasPermission(d)) {
            Vlog.warn("asking Android for permission to use ${d.productName} - tap OK on the pop-up, then press the button again")
            um.requestPermission(d, PendingIntent.getBroadcast(ctx, 0, Intent("uk.samfox.fiestaprobe.USB"), PendingIntent.FLAG_IMMUTABLE))
            return
        }
        val itf = (0 until d.interfaceCount).map { d.getInterface(it) }.first { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
        val eps = (0 until itf.endpointCount).map { itf.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val epIn = eps.first { it.direction == UsbConstants.USB_DIR_IN }
        val epOut = eps.first { it.direction == UsbConstants.USB_DIR_OUT }
        val c = um.openDevice(d) ?: run { Vlog.fail("couldn't open the drive"); return }
        try {
            if (!c.claimInterface(itf, true)) { Vlog.fail("drive is busy (Fiesta Home's CD player may be using it - that's fine)"); return }
            val cdb = byteArrayOf(0x1B, 0, 0, 0, when (what) { 0 -> 0x00; 1 -> 0x01; else -> 0x02 }.toByte(), 0)
            val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x43425355); putInt(0x1234); putInt(0); put(0); put(0); put(cdb.size.toByte()); put(cdb)
            }.array()
            val s = c.bulkTransfer(epOut, cbw, 31, 15000)
            val csw = ByteArray(13)
            val r = c.bulkTransfer(epIn, csw, 13, 30000)
            if (s == 31 && r == 13 && csw[12].toInt() == 0) Vlog.ok("CD $label done") else Vlog.fail("CD $label: drive answered status ${if (r == 13) csw[12] else "none"} (sent $s, got $r)")
            c.releaseInterface(itf)
        } finally { c.close() }
    }

    /** Tries to switch a USB device off in the kernel (authorized=0). Needs system or root. */
    fun authorize(sysPath: String, on: Boolean) {
        Vlog.step("USB ${if (on) "on" else "off"}: $sysPath")
        if (!Priv.writeSys("$sysPath/authorized", if (on) "1" else "0"))
            Vlog.warn("can't switch this port by software on this unit. The power line on these boards is usually always on; use the CD 'spin down' button, or a switched 12V supply for the drive.")
    }

    fun sysDevices(): List<Pair<String, String>> = (File("/sys/bus/usb/devices").listFiles() ?: emptyArray())
        .filter { File(it, "idVendor").exists() }
        .map { d ->
            fun r(n: String) = runCatching { File(d, n).readText().trim() }.getOrDefault("")
            d.absolutePath to "${d.name}  ${r("idVendor")}:${r("idProduct")} ${r("manufacturer")} ${r("product")} · ${r("speed")}Mb/s · max ${r("bMaxPower")} · ${if (r("authorized") == "0") "OFF" else "on"}"
        }
}

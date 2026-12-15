/*
 * Fiesta CD — USB CD drive access.
 *
 * Adapted from UsbScsiDrive.kt / UsbCompat.kt in UCRT (Uyatame CD Ripping Tool),
 * https://github.com/uyatame/Uyatame-CD-Ripping-Tool-UCRT — GPL-3.0.
 * Trimmed to the read-only commands a CD player needs, with English messages.
 * This file is distributed under the GNU General Public License v3.0.
 */
package uk.samfox.fiestacd.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ScsiException(val senseKey: Int, val asc: Int, val ascq: Int, message: String) : Exception(message)

data class TocTrack(val number: Int, val startLba: Int, val endLba: Int, val isAudio: Boolean)

private fun cdb(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

private fun be32(d: ByteArray, o: Int): Long =
    ((d[o].toLong() and 0xFF) shl 24) or ((d[o + 1].toLong() and 0xFF) shl 16) or
        ((d[o + 2].toLong() and 0xFF) shl 8) or (d[o + 3].toLong() and 0xFF)

/** Sends SCSI/MMC commands to a USB optical drive over Bulk-Only Transport. No root needed. */
class UsbScsiDrive private constructor(
    private val connection: UsbDeviceConnection,
    private val itf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    val name: String,
    val deviceName: String,
) {
    private var tag = 0x100
    private var sectorType = 0x04

    companion object {
        /** Finds the Bulk-Only (protocol 0x50) mass-storage interface. */
        fun findInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val f = device.getInterface(i)
                if (f.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && f.interfaceProtocol == 0x50) {
                    var hasIn = false
                    var hasOut = false
                    for (j in 0 until f.endpointCount) {
                        val ep = f.getEndpoint(j)
                        if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                            if (ep.direction == UsbConstants.USB_DIR_IN) hasIn = true else hasOut = true
                        }
                    }
                    if (hasIn && hasOut) return f
                }
            }
            return null
        }

        fun open(manager: UsbManager, device: UsbDevice): UsbScsiDrive {
            val itf = findInterface(device) ?: throw IllegalStateException("No USB CD drive interface found")
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(i)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
                }
            }
            if (epIn == null || epOut == null) throw IllegalStateException("No USB data endpoints found")
            val conn = manager.openDevice(device) ?: throw IllegalStateException("Cannot open the USB drive")
            var claimed = false
            for (attempt in 1..5) {
                if (conn.claimInterface(itf, true)) { claimed = true; break }
                Thread.sleep(400)
            }
            if (!claimed) {
                conn.close()
                throw IllegalStateException("Cannot take control of the USB drive")
            }
            if (Build.VERSION.SDK_INT >= 21) runCatching { conn.setInterface(itf) }
            // Fiesta: the unit's own USB-storage driver talks to the drive before we take it, and we take it by
            // force - often in the middle of one of its commands. The drive is then still waiting to finish that
            // command, so our first command (the track list) hangs until the connection is reopened (15 Dec logs:
            // 31 s hang, then 7 ms after reopening). A standard mass-storage reset clears that half-finished
            // command straight away, so the first read answers at once.
            runCatching {
                conn.controlTransfer(0x21, 0xFF, 0, itf.id, null, 0, 2000) // Bulk-Only Mass Storage Reset
                conn.controlTransfer(0x02, 0x01, 0, epIn!!.address, null, 0, 2000) // clear halt IN
                conn.controlTransfer(0x02, 0x01, 0, epOut!!.address, null, 0, 2000) // clear halt OUT
            }
            val n = if (Build.VERSION.SDK_INT >= 21) {
                listOfNotNull(device.manufacturerName, device.productName).joinToString(" ")
            } else ""
            return UsbScsiDrive(conn, itf, epIn, epOut, n.ifBlank { device.deviceName }, device.deviceName)
        }
    }

    /**
     * Fiesta: grab the drive again, by force. If the unit's own USB-storage driver (or anything
     * else) has slipped in and taken it, this throws it off and gives the drive back to us.
     * Cheap, so it's done on every check.
     */
    @Synchronized
    fun reclaim(): Boolean = runCatching { connection.claimInterface(itf, true) }.getOrDefault(false)

    @Synchronized
    fun close() {
        runCatching { connection.releaseInterface(itf) }
        runCatching { connection.close() }
    }

    private fun clearHalt(ep: UsbEndpoint) {
        connection.controlTransfer(0x02, 0x01, 0, ep.address, null, 0, 2000)
    }

    /** Bulk-Only reset recovery, used when communication gets stuck. */
    private fun resetRecovery() {
        runCatching { connection.controlTransfer(0x21, 0xFF, 0, itf.id, null, 0, 2000) }
        runCatching { clearHalt(epIn) }
        runCatching { clearHalt(epOut) }
    }

    private fun bulkIn(buf: ByteArray, off: Int, len: Int, timeout: Int): Int =
        if (off == 0) connection.bulkTransfer(epIn, buf, len, timeout)
        else connection.bulkTransfer(epIn, buf, off, len, timeout)

    @Synchronized
    fun execute(cdb: ByteArray, inLen: Int, timeout: Int = 8000, withSense: Boolean = true): ByteArray {
        val data = ByteArray(inLen)
        val cbw = ByteArray(31)
        val bb = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
        val t = tag++
        bb.putInt(0x43425355)
        bb.putInt(t)
        bb.putInt(inLen)
        bb.put(if (inLen > 0) 0x80.toByte() else 0.toByte())
        bb.put(0.toByte())
        bb.put(cdb.size.toByte())
        bb.put(cdb)
        if (connection.bulkTransfer(epOut, cbw, 31, timeout) != 31) {
            resetRecovery()
            throw ScsiException(-1, 0, 0, "USB send failed")
        }
        var got = 0
        var dataFail = false
        while (got < inLen) {
            val n = minOf(16384, inLen - got)
            val r = bulkIn(data, got, n, timeout)
            if (r < 0) {
                dataFail = true
                runCatching { clearHalt(epIn) }
                break
            }
            got += r
            if (r < n) break
        }
        val csw = ByteArray(13)
        var r = connection.bulkTransfer(epIn, csw, 13, timeout)
        if (r != 13) {
            runCatching { clearHalt(epIn) }
            r = connection.bulkTransfer(epIn, csw, 13, timeout)
            if (r != 13) {
                resetRecovery()
                throw ScsiException(-1, 0, 0, "USB receive failed (drive may have been unplugged)")
            }
        }
        if (ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN).int != 0x53425355) {
            resetRecovery()
            throw ScsiException(-1, 0, 0, "Invalid USB response")
        }
        val status = csw[12].toInt()
        if (status == 2) {
            resetRecovery()
            throw ScsiException(-1, 0, 0, "USB phase error")
        }
        if (status != 0 || dataFail) {
            if (!withSense) throw ScsiException(-1, 0, 0, "Drive command failed")
            val s = try {
                execute(cdb(0x03, 0, 0, 0, 18, 0), 18, withSense = false).copyOf(18)
            } catch (e: Exception) {
                throw ScsiException(-1, 0, 0, "Drive command failed")
            }
            val key = s[2].toInt() and 0x0F
            val asc = s[12].toInt() and 0xFF
            val ascq = s[13].toInt() and 0xFF
            throw ScsiException(key, asc, ascq, "Drive error key=%X asc=%02X ascq=%02X".format(key, asc, ascq))
        }
        return if (got == inLen) data else data.copyOf(got)
    }

    /** Throws if no disc is ready (sense key 2 = not ready / no disc). */
    fun testUnitReady() { execute(cdb(0, 0, 0, 0, 0, 0), 0, timeout = 4000) }

    /** Clear a stuck command without letting go of the drive. */
    fun recover() = resetRecovery()

    /** Track list and lead-out LBA. Falls back to MSF format if the drive rejects LBA format. */
    fun readToc(): Pair<List<TocTrack>, Int> {
        var msf = false
        val d = try {
            execute(cdb(0x43, 0, 0, 0, 0, 0, 1, 0x03, 0x24, 0), 804, timeout = 10000)
        } catch (e: ScsiException) {
            if (e.senseKey == -1) throw e
            msf = true
            execute(cdb(0x43, 0x02, 0, 0, 0, 0, 1, 0x03, 0x24, 0), 804, timeout = 10000)
        }
        if (d.size < 4) throw ScsiException(-1, 0, 0, "Track list too short")
        val len = ((d[0].toInt() and 0xFF) shl 8) or (d[1].toInt() and 0xFF)
        val cnt = (len - 2) / 8
        val e = ArrayList<Triple<Int, Int, Int>>()
        for (i in 0 until cnt) {
            val o = 4 + i * 8
            if (o + 8 > d.size) break
            val lba = if (msf) {
                ((d[o + 5].toInt() and 0xFF) * 60 + (d[o + 6].toInt() and 0xFF)) * 75 +
                    (d[o + 7].toInt() and 0xFF) - 150
            } else be32(d, o + 4).toInt()
            e.add(Triple(d[o + 2].toInt() and 0xFF, d[o + 1].toInt() and 0x0F, lba))
        }
        val leadOut = e.firstOrNull { it.first == 0xAA }?.third ?: 0
        val real = e.filter { it.first in 1..99 }
        if (real.isEmpty()) throw ScsiException(-1, 0, 0, "No tracks on this disc")
        val tracks = real.mapIndexed { i, t ->
            val audio = (t.second and 0x4) == 0
            val next = real.getOrNull(i + 1)
            var end = next?.third ?: leadOut
            if (audio && next != null && (next.second and 0x4) != 0) {
                end = (next.third - 11400).coerceAtLeast(t.third + 1)
            }
            TocTrack(t.first, t.third, end, audio)
        }
        return tracks to leadOut
    }

    /** Read speed in kB/s (1x = 176). 0 = maximum. A low speed keeps the drive quiet. */
    fun setSpeed(speedKbps: Int) {
        val s = if (speedKbps <= 0) 0xFFFF else speedKbps.coerceAtMost(0xFFFF)
        execute(cdb(0xBB, 0, (s shr 8) and 0xFF, s and 0xFF, 0xFF, 0xFF, 0, 0, 0, 0, 0, 0), 0)
    }

    private fun readCdRaw(lba: Int, count: Int): ByteArray = execute(
        cdb(
            0xBE, sectorType,
            (lba shr 24) and 0xFF, (lba shr 16) and 0xFF, (lba shr 8) and 0xFF, lba and 0xFF,
            (count shr 16) and 0xFF, (count shr 8) and 0xFF, count and 0xFF,
            0x10, 0, 0,
        ),
        count * 2352,
    )

    /** Reads raw audio sectors: 2352 bytes each = 588 stereo 16-bit little-endian samples. */
    fun readCd(lba: Int, count: Int): ByteArray {
        try {
            return readCdRaw(lba, count)
        } catch (e: ScsiException) {
            // Some drives reject the "CD-DA" sector type; retry without it
            if (e.senseKey == 5 && e.asc == 0x24 && sectorType != 0) {
                sectorType = 0
                return readCdRaw(lba, count)
            }
            throw e
        }
    }

    fun eject() {
        runCatching { execute(cdb(0x1E, 0, 0, 0, 0, 0), 0) } // allow removal
        execute(cdb(0x1B, 0, 0, 0, 0x02, 0), 0) // eject
    }
}

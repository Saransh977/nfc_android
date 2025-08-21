//package com.example.nfcappandroid
//
//import android.nfc.tech.IsoDep
//import android.util.Log
//
//object EmvParser {
//
//    private const val TAG = "EmvParser"
//
//    fun parseCard(isoDep: IsoDep, aid: ByteArray): Pair<String, String> {
//        // Step 1: SELECT AID
//        val selectAid = buildSelectAid(aid)
//        val selectResp = isoDep.transceive(selectAid)
//        Log.d(TAG, "Select AID response: ${selectResp.toHex()}")
//
//        // Step 2: GET PROCESSING OPTIONS
//        val gpo = buildGetProcessingOptions()
//        val gpoResp = isoDep.transceive(gpo)
//        Log.d(TAG, "GPO response: ${gpoResp.toHex()}")
//
//        if (gpoResp.size < 2 || gpoResp[gpoResp.size - 2] != 0x90.toByte()) {
//            Log.d(TAG, "GPO failed with SW=${String.format("%04X", (gpoResp[gpoResp.size - 2].toInt() and 0xFF) shl 8 or (gpoResp[gpoResp.size - 1].toInt() and 0xFF))}")
//            return Pair("PAN_NOT_FOUND", "0000")
//        }
//
//        // Step 3: Try SFI 1-10 to read records
//        for (sfi in 1..10) {
//            for (rec in 1..10) {
//                try {
//                    val readRecord = byteArrayOf(
//                        0x00, 0xB2.toByte(), rec.toByte(),
//                        ((sfi shl 3) or 4).toByte(), 0x00
//                    )
//                    val recordResp = isoDep.transceive(readRecord)
//                    if (recordResp.size > 2 && recordResp.endsWith9000()) {
//                        val recordHex = recordResp.toHex()
//                        if (recordHex.contains("57")) {
//                            val track2 = extractTagValue(recordResp, 0x57.toByte())
//                            if (track2 != null) {
//                                return parseTrack2(track2)
//                            }
//                        }
//                    }
//                } catch (e: Exception) {
//                    // ignore failed records
//                }
//            }
//        }
//        return Pair("PAN_NOT_FOUND", "0000")
//    }
//
//    private fun buildSelectAid(aid: ByteArray): ByteArray {
//        val len = aid.size
//        val command = ByteArray(6 + len)
//        command[0] = 0x00
//        command[1] = (0xA4).toByte()
//        command[2] = 0x04
//        command[3] = 0x00
//        command[4] = len.toByte()
//        System.arraycopy(aid, 0, command, 5, len)
//        command[5 + len] = 0x00
//        return command
//    }
//
//    private fun buildGetProcessingOptions(): ByteArray {
//        // simplest PDOL (no data)
//        return byteArrayOf(0x80.toByte(), 0xA8.toByte(), 0x00, 0x00, 0x02, 0x83.toByte(), 0x00, 0x00)
//    }
//
//    private fun extractTagValue(resp: ByteArray, tag: Byte): ByteArray? {
//        var i = 0
//        while (i < resp.size - 2) {
//            if (resp[i] == tag) {
//                val len = resp[i + 1].toInt()
//                return resp.copyOfRange(i + 2, i + 2 + len)
//            }
//            i++
//        }
//        return null
//    }
//
//    private fun parseTrack2(track2: ByteArray): Pair<String, String> {
//        val hex = track2.toHex()
//        val parts = hex.split("D")
//        val pan = parts[0]
//        val expiry = if (parts.size > 1 && parts[1].length >= 4) {
//            parts[1].substring(0, 4)
//        } else "0000"
//        return Pair(pan, expiry)
//    }
//
//    private fun ByteArray.endsWith9000(): Boolean {
//        return this.size >= 2 &&
//                this[this.size - 2] == 0x90.toByte() &&
//                this[this.size - 1] == 0x00.toByte()
//    }
//}

package com.example.nfcappandroid

import android.nfc.tech.IsoDep
import android.util.Log
import kotlin.math.min

object EmvParser {
    private const val TAG = "EmvParser"

    // SELECT PPSE (2PAY.SYS.DDF01)
    fun selectPpse(iso: IsoDep): ByteArray {
        val ppse = "325041592E5359532E4444463031".hexToBytes()
        val cmd = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, ppse.size.toByte()) + ppse + 0x00
        return iso.transceive(cmd)
    }

    // SELECT AID
    fun selectAid(iso: IsoDep, aid: ByteArray): ByteArray {
        val cmd = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) + aid + 0x00
        return iso.transceive(cmd)
    }

    // Build + send GET PROCESSING OPTIONS respecting PDOL
    fun getProcessingOptions(iso: IsoDep, pdol: ByteArray?): ByteArray {
        val df: ByteArray = if (pdol != null && pdol.isNotEmpty()) {
            val payload = EmvUtils.buildPdolPayload(pdol)
            byteArrayOf(0x83.toByte(), payload.size.toByte()) + payload
        } else {
            byteArrayOf(0x83.toByte(), 0x00)
        }
        val cmd = byteArrayOf(0x80.toByte(), 0xA8.toByte(), 0x00, 0x00, df.size.toByte()) + df + 0x00
        Log.d(TAG, "Sending GPO: ${cmd.toHex()}")
        return iso.transceive(cmd)
    }

    // Parse AFL from GPO and read all records
    fun readAllRecords(iso: IsoDep, gpoResp: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        val body = EmvUtils.stripStatus(gpoResp) ?: return out

        val afl: ByteArray? = when {
            body.isNotEmpty() && body[0] == 0x77.toByte() ->
                EmvUtils.findTagValue(body, byteArrayOf(0x94.toByte()))
            body.isNotEmpty() && body[0] == 0x80.toByte() ->
                if (body.size >= 5) body.copyOfRange(4, body.size) else null
            else -> null
        }
        if (afl == null || afl.isEmpty()) {
            Log.d(TAG, "No AFL found in GPO")
            return out
        }

        var i = 0
        while (i + 3 < afl.size) {
            val sfi = (afl[i].toInt() and 0xFF) shr 3
            val firstRec = afl[i + 1].toInt() and 0xFF
            val lastRec = afl[i + 2].toInt() and 0xFF
            for (rec in firstRec..lastRec) {
                try {
                    val p2 = ((sfi shl 3) or 0x04).toByte()
                    val cmd = byteArrayOf(0x00, 0xB2.toByte(), rec.toByte(), p2, 0x00)
                    val rr = iso.transceive(cmd)
                    if (rr.endsWith9000()) {
                        Log.d(TAG, "READ RECORD sfi=$sfi rec=$rec => ${rr.toHex()}")
                        out.add(rr)
                    }
                } catch (_: Exception) { /* ignore */ }
            }
            i += 4
        }
        return out
    }

    /** High-level: parse card → (PAN, Expiry) */
    fun parseCard(iso: IsoDep, aid: ByteArray): Pair<String, String> {
        val sel = selectAid(iso, aid)
        Log.d(TAG, "Select AID response: ${sel.toHex()}")

        val pdol = EmvUtils.extractPdol(sel)
        val gpo = getProcessingOptions(iso, pdol)
        Log.d(TAG, "GPO response: ${gpo.toHex()}")

        if (!gpo.endsWith9000()) {
            Log.d(TAG, "GPO failed SW=${gpo.getSw()}")
            return "PAN_NOT_FOUND" to "0000"
        }

        val records = readAllRecords(iso, gpo)
        for (rec in records) {
            val pan = EmvUtils.extractPan(rec)
            val exp = EmvUtils.extractExpiry(rec)
            if (pan != null && exp != null) return pan to exp
        }
        // Fallback: brute-force a few records if AFL didn't list data
        for (sfi in 1..10) {
            for (rec in 1..10) {
                try {
                    val p2 = ((sfi shl 3) or 0x04).toByte()
                    val cmd = byteArrayOf(0x00, 0xB2.toByte(), rec.toByte(), p2, 0x00)
                    val rr = iso.transceive(cmd)
                    if (rr.endsWith9000()) {
                        val pan = EmvUtils.extractPan(rr)
                        val exp = EmvUtils.extractExpiry(rr)
                        if (pan != null && exp != null) return pan to exp
                    }
                } catch (_: Exception) {}
            }
        }
        return "PAN_NOT_FOUND" to "0000"
    }
}

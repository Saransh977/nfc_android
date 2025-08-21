//package com.example.nfcappandroid
//
//import android.util.Log
//
//object EmvUtils {
//
//    private const val TAG = "EmvUtils"
//
//    fun extractAIDs(resp: ByteArray): List<ByteArray> {
//        val aids = mutableListOf<ByteArray>()
//        val hex = resp.toHex()
//
//        // Look for "4F" tag (AID)
//        var index = 0
//        while (index < resp.size - 2) {
//            if (resp[index] == 0x4F.toByte()) {
//                val len = resp[index + 1].toInt()
//                val aid = resp.copyOfRange(index + 2, index + 2 + len)
//                aids.add(aid)
//                Log.d(TAG, "Found AID: ${aid.toHex()}")
//                index += 2 + len
//            } else {
//                index++
//            }
//        }
//        return aids
//    }
//}
//

package com.example.nfcappandroid

import android.util.Log
import java.util.Calendar
import kotlin.random.Random

object EmvUtils {
    private const val TAG = "EmvUtils"

    fun stripStatus(resp: ByteArray): ByteArray? =
        if (resp.size >= 2) resp.copyOfRange(0, resp.size - 2) else null

    /** Walk a BER-TLV buffer and invoke visitor(tag,value) for every element (nested supported). */
    fun walkTlv(data: ByteArray, visitor: (tag: ByteArray, value: ByteArray) -> Unit) {
        fun parseTag(buf: ByteArray, start: Int): Pair<ByteArray, Int> {
            var i = start
            if (i >= buf.size) return byteArrayOf() to i
            val first = buf[i++]
            val tagBytes = mutableListOf(first)
            if ((first.toInt() and 0x1F) == 0x1F) {
                while (i < buf.size) {
                    val b = buf[i++]
                    tagBytes.add(b)
                    if ((b.toInt() and 0x80) == 0) break
                }
            }
            return tagBytes.toByteArray() to i
        }
        fun parseLen(buf: ByteArray, start: Int): Pair<Int, Int> {
            var i = start
            if (i >= buf.size) return 0 to i
            val b = buf[i++].toInt() and 0xFF
            if (b < 0x80) return b to i
            val count = b and 0x7F
            var len = 0
            repeat(count) {
                if (i >= buf.size) return 0 to i
                len = (len shl 8) or (buf[i++].toInt() and 0xFF)
            }
            return len to i
        }
        var i = 0
        while (i < data.size) {
            val (tag, afterTag) = parseTag(data, i)
            if (tag.isEmpty()) break
            val (len, afterLen) = parseLen(data, afterTag)
            if (afterLen + len > data.size) break
            val value = data.copyOfRange(afterLen, afterLen + len)
            visitor(tag, value)

            // constructed?
            val constructed = (tag[0].toInt() and 0x20) != 0
            if (constructed && value.isNotEmpty()) {
                walkTlv(value, visitor)
            }
            i = afterLen + len
        }
    }

    /** Find a tag anywhere in TLV (handles nesting). */
    fun findTagValue(tlv: ByteArray, wantedTag: ByteArray): ByteArray? {
        var found: ByteArray? = null
        walkTlv(tlv) { tag, value ->
            if (tag.contentEquals(wantedTag)) found = value
        }
        return found
    }

    /** Extract all AIDs (4F) from PPSE SELECT response. */
    fun extractAIDs(resp: ByteArray): List<ByteArray> {
        val aids = mutableListOf<ByteArray>()
        val body = stripStatus(resp) ?: return aids
        walkTlv(body) { tag, value ->
            if (tag.contentEquals(byteArrayOf(0x4F))) {
                aids.add(value)
                Log.d(TAG, "Found AID: ${value.toHex()}")
            }
        }
        return aids
    }

    /** Extract PDOL (9F38) from SELECT AID response. */
    fun extractPdol(selectResp: ByteArray): ByteArray? {
        val body = stripStatus(selectResp) ?: return null
        return findTagValue(body, byteArrayOf(0x9F.toByte(), 0x38.toByte()))
    }

    /** Compute total DOL payload length from a DOL definition. */
    fun calcDolDataLen(dol: ByteArray): Int {
        var i = 0
        var total = 0
        while (i < dol.size) {
            // parse tag
            var tagEnd = i + 1
            if ((dol[i].toInt() and 0x1F) == 0x1F) {
                while (tagEnd < dol.size && (dol[tagEnd].toInt() and 0x80) == 0x80) tagEnd++
                tagEnd++
            }
            if (tagEnd >= dol.size) break
            val len = dol[tagEnd].toInt() and 0xFF
            total += len
            i = tagEnd + 1
        }
        return total
    }

    /** Build PDOL payload (zeros by default, but we fill common tags sensibly). */
    fun buildPdolPayload(pdol: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        var i = 0
        while (i < pdol.size) {
            // parse tag
            val tag = mutableListOf<Byte>()
            var first = pdol[i++]
            tag.add(first)
            if ((first.toInt() and 0x1F) == 0x1F) {
                while (i < pdol.size) {
                    val b = pdol[i++]
                    tag.add(b)
                    if ((b.toInt() and 0x80) == 0) break
                }
            }
            if (i >= pdol.size) break
            val len = pdol[i++].toInt() and 0xFF

            val tagHex = tag.toByteArray().toHex()
            val value = when (tagHex) {
                "9F66" -> byteArrayOf(0x36, 0x00, 0x00, 0x00) // TTQ contactless, magstripe/EMV allowed
                "9F02" -> ByteArray(len) { 0x00 }             // Amount, Authorised (6)
                "9F03" -> ByteArray(len) { 0x00 }             // Amount, Other (6)
                "9F1A" -> byteArrayOf(0x035, 0x06)            // Country code (ISO) e.g., 03506? (Set YOURS)
                "95"   -> ByteArray(len) { 0x00 }             // TVR (5)
                "5F2A" -> byteArrayOf(0x035, 0x06)            // Currency code (Set YOURS)
                "9A"   -> currentDateYYMMDD()                 // Date (3)
                "9C"   -> byteArrayOf(0x00)                   // Txn type (purchase)
                "9F37" -> Random.nextBytes(len)               // Unpredictable number (4)
                "9F35" -> byteArrayOf(0x22)                   // Terminal type
                else   -> ByteArray(len) { 0x00 }             // default fill
            }
            if (value.size != len) {
                // pad or trim to len
                val adjusted = ByteArray(len) { idx -> if (idx < value.size) value[idx] else 0x00 }
                out.addAll(adjusted.toList())
            } else {
                out.addAll(value.toList())
            }
        }
        return out.toByteArray()
    }

    private fun currentDateYYMMDD(): ByteArray {
        val c = Calendar.getInstance()
        val yy = (c.get(Calendar.YEAR) % 100)
        val mm = c.get(Calendar.MONTH) + 1
        val dd = c.get(Calendar.DAY_OF_MONTH)
        return byteArrayOf(yy.toByte(), mm.toByte(), dd.toByte())
    }

    /** Extract PAN from 5A or 57. */
    fun extractPan(record: ByteArray): String? {
        val body = stripStatus(record) ?: record
        findTagValue(body, byteArrayOf(0x5A))?.let { pan ->
            return pan.toHex().trimEnd('F')
        }
        findTagValue(body, byteArrayOf(0x57))?.let { t2 ->
            val hex = t2.toHex()
            val d = hex.indexOf('D')
            if (d > 0) return hex.substring(0, d).trimEnd('F')
        }
        return null
    }

    /** Extract expiry from 5F24 (YYMMDD) or 57 (after 'D' → YYMM). */
//    fun extractExpiry(record: ByteArray): String? {
//        val body = stripStatus(record) ?: record
//        findTagValue(body, byteArrayOf(0x5F, 0x24))?.let { v ->
//            if (v.size >= 2) {
//                val yy = v[0].toInt() and 0xFF
//                val mm = v[1].toInt() and 0xFF
//                return "20%02d/%02d".format(yy, mm)
//            }
//        }
//        findTagValue(body, byteArrayOf(0x57))?.let { t2 ->
//            val hex = t2.toHex()
//            val d = hex.indexOf('D')
//            if (d >= 0 && d + 5 < hex.length) {
//                val yy = hex.substring(d + 1, d + 3)
//                val mm = hex.substring(d + 3, d + 5)
//                return "20$yy/$mm"
//            }
//        }
//        return null
//    }

// yeh wala chala tha
//    fun extractExpiry(record: ByteArray): String? {
//        val body = stripStatus(record) ?: record
//
//        // Try tag 5F24 first
//        findTagValue(body, byteArrayOf(0x5F, 0x24))?.let { v ->
//            if (v.size >= 2) {
//                val yy = v[0].toInt() and 0xFF
//                val mm = v[1].toInt() and 0xFF
//                // Ensure month is valid (01-12)
//                return "20%02d/%02d".format(yy, mm)
//            }
//        }
//
//        // Fallback to Track 2 (tag 57)
//        findTagValue(body, byteArrayOf(0x57))?.let { t2 ->
//            val hex = t2.toHex()
//            val d = hex.indexOf('D')
//            if (d >= 0 && d + 5 < hex.length) {
//                val yy = hex.substring(d + 1, d + 3) // two-digit year
//                val mm = hex.substring(d + 3, d + 5)
//                return "20$yy/$mm" // prepend "20" as string, don't add numbers
//            }
//        }
//
//        return null
//    }


    fun extractExpiry(record: ByteArray): String? {
        val body = stripStatus(record) ?: record

        // 1️⃣ Try tag 5F24 first (preferred)
        findTagValue(body, byteArrayOf(0x5F, 0x24))?.let { v ->
            if (v.size >= 2) {
                val yy = v[0].toInt() and 0xFF
                val mm = v[1].toInt() and 0xFF
                if (mm in 1..12) { // validate month
                    return "20%02d/%02d".format(yy, mm)
                }
            }
        }

        // 2️⃣ Fallback to Track 2 (tag 57)
        findTagValue(body, byteArrayOf(0x57))?.let { t2 ->
            val hex = t2.toHex()
            val dIndex = hex.indexOf('D')
            if (dIndex >= 0 && dIndex + 4 < hex.length) {
                val yy = hex.substring(dIndex + 1, dIndex + 3)
                val mm = hex.substring(dIndex + 3, dIndex + 5)

                // Validate month
                val mmInt = mm.toIntOrNull()
                if (mmInt != null && mmInt in 1..12) {
                    return "20$yy/$mm"
                }
            }
        }

        // 3️⃣ Could not find valid expiry
        return null
    }


}

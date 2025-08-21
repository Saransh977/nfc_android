
//package com.example.nfcappandroid
//
//fun ByteArray.toHex(): String =
//    joinToString("") { "%02X".format(it) }
//
//fun ByteArray.endsWith9000(): Boolean =
//    size >= 2 && this[size - 2] == 0x90.toByte() && this[size - 1] == 0x00.toByte()
//
//fun ByteArray.getSw(): String =
//    if (size >= 2) "%02X%02X".format(this[size - 2], this[size - 1]) else "0000"

package com.example.nfcappandroid

fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

fun ByteArray.endsWith9000(): Boolean =
    size >= 2 && this[size - 2] == 0x90.toByte() && this[size - 1] == 0x00.toByte()

fun ByteArray.getSw(): String =
    if (size >= 2) "%02X%02X".format(this[size - 2], this[size - 1]) else "0000"

fun String.hexToBytes(): ByteArray {
    val s = this.replace("\\s".toRegex(), "")
    require(s.length % 2 == 0) { "Hex string must have even length" }
    return ByteArray(s.length / 2) { i ->
        s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}


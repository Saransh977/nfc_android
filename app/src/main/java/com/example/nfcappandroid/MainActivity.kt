//package com.example.nfcappandroid
//
//import android.app.PendingIntent
//import android.content.Intent
//import android.nfc.NfcAdapter
//import android.nfc.Tag
//import android.nfc.tech.IsoDep
//import android.os.Bundle
//import android.util.Log
//import android.widget.TextView
//import androidx.appcompat.app.AppCompatActivity
//
//class MainActivity : AppCompatActivity() {
//
//    private lateinit var nfcAdapter: NfcAdapter
//    private lateinit var textView: TextView
//
//    companion object {
//        private const val TAG = "MainActivity"
//    }
//
//    override fun onCreate(savedInstanceState: Bundle?) {
//        super.onCreate(savedInstanceState)
//        setContentView(R.layout.activity_main)
//
//        textView = findViewById(R.id.textView)  // 👈 bind it
//
//        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
//        if (nfcAdapter == null) {
//            textView.text = "NFC not supported on this device"
//            return
//        }
//    }
//
//    override fun onResume() {
//        super.onResume()
//        val intent = Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
//        val pendingIntent = PendingIntent.getActivity(
//            this, 0, intent,
//            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
//        )
//        nfcAdapter.enableForegroundDispatch(this, pendingIntent, null, null)
//    }
//
//    override fun onPause() {
//        super.onPause()
//        nfcAdapter.disableForegroundDispatch(this)
//    }
//
//    override fun onNewIntent(intent: Intent) {
//        super.onNewIntent(intent)
//        if (NfcAdapter.ACTION_TAG_DISCOVERED == intent.action) {
//            val tag: Tag? = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
//            tag?.let { handleTag(it) }
//        }
//    }
//
//    private fun handleTag(tag: Tag) {
//        val isoDep = IsoDep.get(tag)
//        if (isoDep == null) {
//            Log.d(TAG, "IsoDep not supported")
//            return
//        }
//
//        isoDep.connect()
//        Log.d(TAG, "IsoDep connected")
//
//        // Step 1: Select PPSE (2PAY.SYS.DDF01)
//        val selectPpse = byteArrayOf(
//            0x00, (0xA4).toByte(), 0x04, 0x00,
//            0x0E, // length
//            0x32, 0x50, 0x41, 0x59, 0x2E, 0x53, 0x59, 0x53,
//            0x2E, 0x44, 0x44, 0x46, 0x30, 0x31,
//            0x00
//        )
//        val ppseResponse = isoDep.transceive(selectPpse)
//        Log.d(TAG, "PPSE response: ${ppseResponse.toHex()}")
//
//        val aids = EmvUtils.extractAIDs(ppseResponse)
//        Log.d(TAG, "Found ${aids.size} AIDs")
//        if (aids.isEmpty()) {
//            isoDep.close()
//            return
//        }
//
//        // Step 2: Use the first AID
//        val aid = aids[0]
//        val (pan, expiry) = EmvParser.parseCard(isoDep, aid)
//
//        Log.d(TAG, "Card data: $pan / $expiry")
//        runOnUiThread {
//            textView.text = "PAN: $pan\nExpiry: $expiry"
//        }
//
//        isoDep.close()
//    }
//}

package com.example.nfcappandroid

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var nfcAdapter: NfcAdapter
    private lateinit var textView: TextView
    private val http by lazy { OkHttpClient() }
    private var sessionId: String? = null

    companion object {
        private const val TAG = "MainActivity"
        private const val BACKEND = "http://10.100.9.215:3000"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        textView = findViewById(R.id.textView)

        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        if (nfcAdapter == null) {
            textView.text = "NFC not supported on this device"
            return
        }

        // Read session from deep link (myapp://nfc?session=...)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        // deep link
        val data: Uri? = intent.data
        data?.getQueryParameter("session")?.let { sessionId = it }

        if (NfcAdapter.ACTION_TAG_DISCOVERED == intent.action ||
            NfcAdapter.ACTION_TECH_DISCOVERED == intent.action ||
            NfcAdapter.ACTION_NDEF_DISCOVERED == intent.action) {
            val tag: Tag? = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
            tag?.let { handleTag(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        val i = Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            this, 0, i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nfcAdapter.enableForegroundDispatch(this, pi, null, null)
    }

    override fun onPause() {
        super.onPause()
        nfcAdapter.disableForegroundDispatch(this)
    }

    private fun handleTag(tag: Tag) {
        val iso = IsoDep.get(tag)
        if (iso == null) {
            Log.d(TAG, "IsoDep not supported")
            return
        }
        try {
            iso.connect()
            Log.d(TAG, "IsoDep connected")

            // SELECT PPSE
            val ppse = EmvParser.selectPpse(iso)
            Log.d(TAG, "PPSE response: ${ppse.toHex()}")

            val aids = EmvUtils.extractAIDs(ppse)
            Log.d(TAG, "Found ${aids.size} AIDs")

            val (pan, expiry) = if (aids.isNotEmpty()) {
                // try AIDs in order
                var res: Pair<String, String>? = null
                for (aid in aids) {
                    try {
                        res = EmvParser.parseCard(iso, aid)
                        if (res.first != "PAN_NOT_FOUND") break
                    } catch (_: Exception) { }
                }
                res ?: ("PAN_NOT_FOUND" to "0000")
            } else {
                // fallback common AIDs if PPSE failed to list
                val fallbackAids = listOf(
                    "A0000000031010", // Visa credit/debit
                    "A0000000041010", // Mastercard
                    "A0000005241010", // RuPay debit/credit
                    "A0000001523010"  // RuPay Intl
                ).map { it.hexToBytes() }
                var res: Pair<String, String> = "PAN_NOT_FOUND" to "0000"
                for (aid in fallbackAids) {
                    try {
                        res = EmvParser.parseCard(iso, aid)
                        if (res.first != "PAN_NOT_FOUND") break
                    } catch (_: Exception) { }
                }
                res
            }

            Log.d(TAG, "Card data: ${pan} / ${expiry}")
            runOnUiThread {
                textView.text = "PAN: $pan\nExpiry: $expiry"
            }

            // If we have a session from the web, POST to backend
            sessionId?.let { sid ->
                if (pan != "PAN_NOT_FOUND") {
                    postToBackend(sid, pan, expiry)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error reading card", t)
            runOnUiThread { textView.text = "Error: ${t.message}" }
        } finally {
            try { iso.close() } catch (_: Exception) {}
        }
    }

    private fun postToBackend(sessionId: String, pan: String, expiry: String) {
        Thread {
            try {
                val json = JSONObject().apply {
                    put("sessionId", sessionId)
                    put("cardNumber", pan)
                    put("expiry", expiry)
                }.toString()
                val req = Request.Builder()
                    .url("$BACKEND/nfc/submit")
                    .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    Log.d(TAG, "Backend submit: ${resp.code}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Backend submit failed", e)
            }
        }.start()
    }
}

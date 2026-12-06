// SPDX-License-Identifier: GPL-3.0-only
package org.stavkey.fido2.ui

import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.PendingIntentHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.stavkey.fido2.R
import org.stavkey.fido2.core.FidoEngine
import org.stavkey.fido2.core.FidoError
import org.stavkey.fido2.core.KeyConnection
import org.stavkey.fido2.core.Prompts
import org.stavkey.fido2.ctap.AssertionResult
import org.stavkey.fido2.ctap.CtapStatus
import org.stavkey.fido2.nfc.NfcTransport
import org.stavkey.fido2.provider.AssetLinks
import org.stavkey.fido2.provider.Caller
import org.stavkey.fido2.provider.CallerRejected
import org.stavkey.fido2.provider.CallerVerifier
import org.stavkey.fido2.util.B64
import org.stavkey.fido2.util.sha256
import org.stavkey.fido2.webauthn.ClientData
import org.stavkey.fido2.webauthn.CreateOptions
import org.stavkey.fido2.webauthn.GetOptions
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Handles one Credential Manager request selected by the user: verifies the caller, waits for an NFC tap (reader mode),
 * runs [FidoEngine] (PIN / account prompts as dialogs) and returns the WebAuthn response JSON to the framework.
 */
class NfcRequestActivity : AppCompatActivity(), Prompts {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val busy = AtomicBoolean(false)
    private val engine = FidoEngine(this)
    private var nfc: NfcAdapter? = null
    private var ready = false
    private var finished = false
    private var isCreate = false
    private var shownError: Pair<FidoError, Boolean>? = null
    /** Transport of the running operation; Cancel sends NFCCTAP_GETRESPONSE cancel through it. */
    @Volatile private var current: NfcTransport? = null

    private lateinit var rpId: String
    private lateinit var clientData: ClientData
    private var createOptions: CreateOptions? = null
    private var getOptions: GetOptions? = null

    private lateinit var statusView: TextView
    private lateinit var nfcSettingsButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // PIN entry
        setContentView(R.layout.activity_nfc_request)
        statusView = findViewById(R.id.status)
        nfcSettingsButton = findViewById(R.id.nfc_settings)
        nfcSettingsButton.setOnClickListener { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        findViewById<Button>(R.id.cancel).setOnClickListener { close() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })

        isCreate = intent.action == ACTION_CREATE
        try {
            parseRequest()
        } catch (e: CallerRejected) {
            Log.w(TAG, "caller rejected: ${e.message}")
            fail(FidoError.NotAllowed(e.message ?: "caller rejected"), security = true)
            return
        } catch (e: Exception) {
            Log.w(TAG, "bad request", e)
            fail(FidoError.NotSupported(getString(R.string.error_bad_request)))
            return
        }
        findViewById<TextView>(R.id.title).text =
            getString(if (isCreate) R.string.title_create else R.string.title_get, rpId)

        nfc = NfcAdapter.getDefaultAdapter(this)
        if (nfc == null) {
            fail(FidoError.NotSupported(getString(R.string.error_no_nfc)))
            return
        }
    }

    /** Reads the framework request, identifies the caller and prepares rpId / client data. */
    private fun parseRequest() {
        val requestJson: String
        val hash: ByteArray?
        val callingAppInfo = if (isCreate) {
            val req = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: throw IllegalArgumentException("no request")
            val pk = req.callingRequest as? CreatePublicKeyCredentialRequest ?: throw IllegalArgumentException("not a passkey request")
            requestJson = pk.requestJson
            hash = pk.clientDataHash
            req.callingAppInfo
        } else {
            val req = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: throw IllegalArgumentException("no request")
            val option = req.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull()
                ?: throw IllegalArgumentException("no passkey option")
            requestJson = option.requestJson
            hash = option.clientDataHash
            req.callingAppInfo
        }
        val json = JSONObject(requestJson)
        val caller = CallerVerifier.identify(this, callingAppInfo)
        // The appid extension is honoured only when a browser that hashes clientDataJSON itself (Chromium) passed it:
        // Chromium validates the AppID before calling Credential Manager (Fido2CredentialRequest.java L656–661). For
        // native apps and browsers without clientDataHash it is dropped (review round 1, F2).
        if (!(caller is Caller.Browser && hash != null)) json.optJSONObject("extensions")?.remove("appid")
        val type = if (isCreate) "webauthn.create" else "webauthn.get"
        val challenge: ByteArray
        val requestedRpId: String?
        if (isCreate) {
            val o = CreateOptions(json); createOptions = o; challenge = o.challenge; requestedRpId = o.rpId
        } else {
            val o = GetOptions(json); getOptions = o; challenge = o.challenge; requestedRpId = o.rpId
        }
        when (caller) {
            is Caller.Browser -> {
                rpId = requestedRpId ?: CallerVerifier.hostOf(caller.origin) ?: throw IllegalArgumentException("no rpId")
                // Browsers that hash clientDataJSON themselves (Chromium) pass the hash and have checked the rpId;
                // otherwise we are the WebAuthn client: rpId must be the origin's host or a parent domain of it
                // (WebAuthn L3 §5.1.3 step 8 / §5.1.4.1 step 7; review round 1, F1).
                if (hash == null && !CallerVerifier.rpIdAllowedForOrigin(rpId, caller.origin)) {
                    throw CallerRejected("rpId $rpId is not valid for ${caller.origin}")
                }
                clientData = if (hash != null) ClientData.fromBrowser(hash) else {
                    val cdj = JSONObject().put("type", type).put("challenge", B64.enc(challenge))
                        .put("origin", caller.origin).put("crossOrigin", false).toString().toByteArray()
                    ClientData(sha256(cdj), cdj)
                }
                ready = true
            }
            is Caller.App -> {
                rpId = requestedRpId ?: throw IllegalArgumentException("no rpId")
                clientData = ClientData.forApp(type, challenge, caller.origin, caller.packageName)
                verifyAppLink(caller)
            }
        }
    }

    private fun verifyAppLink(caller: Caller.App) {
        status(R.string.status_checking_app)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try { AssetLinks.matches(AssetLinks.fetch(rpId), caller.packageName, caller.certSha256) } catch (e: IOException) {
                    Log.w(TAG, "assetlinks fetch failed", e); false
                }
            }
            if (!ok) {
                fail(FidoError.NotAllowed(getString(R.string.error_app_not_linked, caller.packageName, rpId)), security = true)
            } else {
                ready = true
                startReader()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        startReader()
    }

    override fun onPause() {
        super.onPause()
        try { nfc?.disableReaderMode(this) } catch (_: IllegalStateException) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun startReader() {
        val adapter = nfc ?: return
        if (!ready || finished || shownError != null) return
        if (!adapter.isEnabled) {
            status(R.string.status_nfc_off)
            nfcSettingsButton.visibility = View.VISIBLE
            return
        }
        nfcSettingsButton.visibility = View.GONE
        if (!busy.get()) status(R.string.status_tap)
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        adapter.enableReaderMode(this, { tag -> onTag(tag) }, flags, Bundle().apply {
            putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000)
        })
    }

    /** Reader-mode callback (binder thread). One operation at a time. */
    private fun onTag(tag: Tag) {
        if (finished || shownError != null || !busy.compareAndSet(false, true)) return
        scope.launch {
            status(R.string.status_working)
            var transport: NfcTransport? = null
            try {
                transport = withContext(Dispatchers.IO) { NfcTransport.open(tag) }
                current = transport
                // Keep-alive status 2 = STATUS_UPNEEDED, the key waits for a touch (CTAP 2.3 §11.3.5.2).
                transport.framer.onKeepAlive = { s -> if (s == 2) runOnUiThread { status(R.string.status_touch) } }
                val conn = KeyConnection(transport.framer, transport.selectReply)
                val json = runOnIo {
                    if (isCreate) engine.create(conn, createOptions!!, rpId, clientData)
                    else engine.get(conn, getOptions!!, rpId, clientData)
                }
                succeed(json)
            } catch (e: NfcTransport.Companion.NotFidoException) {
                status(R.string.status_not_fido)
            } catch (e: FidoError.PinAuthBlocked) {
                status(R.string.status_pin_auth_blocked)
            } catch (e: FidoError) {
                fail(e)
            } catch (e: IOException) {
                Log.i(TAG, "tag lost / IO error", e)
                status(if (engine.pinPending) R.string.status_tap_after_pin else R.string.status_tap_again)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Anything unexpected from a misbehaving tag must not crash the provider (review round 1, F3).
                Log.w(TAG, "unexpected error", e)
                fail(FidoError.KeyError(CtapStatus.OTHER))
            } finally {
                current = null
                try {
                    // NonCancellable: also close the tag when the activity is being destroyed (review round 1, F6).
                    transport?.let { t -> withContext(NonCancellable + Dispatchers.IO) { t.framer.deselect(); t.close() } }
                } catch (e: Exception) {
                    Log.w(TAG, "tag cleanup", e) // the key may be gone; never let cleanup end the request
                } finally {
                    busy.set(false)
                }
            }
        }
    }

    /** Runs engine code off the main thread; its prompts switch back to the main thread themselves. */
    private suspend fun <T> runOnIo(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun status(res: Int) { statusView.text = getString(res) }

    // ---------------------------------------------------------------- Prompts

    override suspend fun pin(retries: Int?, wrong: Boolean, tooShort: Boolean, minLength: Int): String? =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val input = EditText(this@NfcRequestActivity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    hint = getString(R.string.pin_hint)
                }
                val msg = buildString {
                    when {
                        tooShort -> append(resources.getQuantityString(R.plurals.pin_too_short, minLength, minLength))
                        wrong -> append(getString(R.string.pin_wrong))
                        else -> append(getString(R.string.pin_prompt))
                    }
                    if (retries != null) append("\n").append(getString(R.string.pin_retries, retries))
                    append("\n").append(getString(R.string.pin_keep_key))
                }
                val dialog = AlertDialog.Builder(this@NfcRequestActivity)
                    .setTitle(R.string.pin_title)
                    .setMessage(msg)
                    .setView(input)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok) { _, _ -> if (cont.isActive) cont.resume(input.text.toString()) }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> if (cont.isActive) cont.resume(null) }
                    .create()
                secureShow(dialog)
                cont.invokeOnCancellation { dialog.dismiss() }
            }
        }

    override suspend fun chooseAccount(accounts: List<AssertionResult>): Int? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val labels = accounts.map { a ->
                val n = a.userName; val d = a.userDisplayName
                when {
                    !d.isNullOrEmpty() && !n.isNullOrEmpty() && d != n -> "$d ($n)"
                    !n.isNullOrEmpty() -> n
                    !d.isNullOrEmpty() -> d
                    else -> getString(R.string.account_unnamed)
                }
            }.toTypedArray()
            val dialog = AlertDialog.Builder(this@NfcRequestActivity)
                .setTitle(R.string.account_title)
                .setItems(labels) { _, which -> if (cont.isActive) cont.resume(which) }
                .setNegativeButton(android.R.string.cancel) { _, _ -> if (cont.isActive) cont.resume(null) }
                .setCancelable(false)
                .create()
            secureShow(dialog)
            cont.invokeOnCancellation { dialog.dismiss() }
        }
    }

    /** Dialogs are separate windows: FLAG_SECURE must be set on each (review round 1, F4). */
    private fun secureShow(dialog: AlertDialog) {
        dialog.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    // ---------------------------------------------------------------- results

    private fun succeed(json: String) {
        if (finished) return
        finished = true
        val result = Intent()
        if (isCreate) PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(json))
        else PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(json)))
        setResult(RESULT_OK, result)
        finish()
    }

    /** Cancel / Close button and back: returns the error being shown, or a cancellation. */
    private fun close() {
        current?.framer?.cancelRequested = true
        val e = shownError
        if (e != null) deliver(e.first, e.second) else fail(FidoError.Cancelled())
    }

    /** Cancellation is returned at once; other errors are shown until the user closes the screen. */
    private fun fail(e: FidoError, security: Boolean = false) {
        if (finished) return
        if (e is FidoError.Cancelled) { deliver(e, false); return }
        shownError = e to security
        ready = false
        try { nfc?.disableReaderMode(this) } catch (_: IllegalStateException) {}
        statusView.text = getString(R.string.status_error, e.message)
        nfcSettingsButton.visibility = View.GONE
        findViewById<Button>(R.id.cancel).setText(R.string.close)
    }

    private fun deliver(e: FidoError, security: Boolean) {
        if (finished) return
        finished = true
        val msg = e.message
        val result = Intent()
        if (isCreate) {
            val ex: CreateCredentialException = when (e) {
                is FidoError.Cancelled -> CreateCredentialCancellationException(msg)
                is FidoError.Excluded -> CreatePublicKeyCredentialDomException(InvalidStateError(), msg)
                is FidoError.NotSupported -> CreatePublicKeyCredentialDomException(NotSupportedError(), msg)
                else -> CreatePublicKeyCredentialDomException(if (security) SecurityError() else NotAllowedError(), msg)
            }
            PendingIntentHandler.setCreateCredentialException(result, ex)
        } else {
            val ex: GetCredentialException = when (e) {
                is FidoError.Cancelled -> GetCredentialCancellationException(msg)
                is FidoError.NotSupported -> GetPublicKeyCredentialDomException(NotSupportedError(), msg)
                else -> GetPublicKeyCredentialDomException(if (security) SecurityError() else NotAllowedError(), msg)
            }
            PendingIntentHandler.setGetCredentialException(result, ex)
        }
        setResult(if (e is FidoError.Cancelled) RESULT_CANCELED else RESULT_OK, result)
        finish()
    }

    companion object {
        private const val TAG = "NfcRequestActivity"
        const val ACTION_CREATE = "org.stavkey.fido2.CREATE"
        const val ACTION_GET = "org.stavkey.fido2.GET"
    }
}

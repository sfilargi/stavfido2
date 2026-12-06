// SPDX-License-Identifier: GPL-3.0-only
package org.stavkey.fido2.ui

import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.credentials.CredentialManager
import org.stavkey.fido2.R

/** Launcher screen: NFC state and a shortcut to enable stavfido2 as a credential provider. */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<Button>(R.id.open_provider_settings).setOnClickListener {
            try {
                CredentialManager.create(this).createSettingsPendingIntent().send()
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        findViewById<Button>(R.id.open_nfc_settings).setOnClickListener { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
    }

    override fun onResume() {
        super.onResume()
        val adapter = NfcAdapter.getDefaultAdapter(this)
        findViewById<TextView>(R.id.nfc_state).setText(
            when {
                adapter == null -> R.string.main_nfc_missing
                adapter.isEnabled -> R.string.main_nfc_on
                else -> R.string.main_nfc_off
            }
        )
    }
}

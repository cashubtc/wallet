package com.cashu.me.Core.Services

import android.nfc.NdefMessage
import android.nfc.NdefRecord

object NFCReaderDelegate {
    fun decodeMessage(message: NdefMessage): List<String> =
        message.records.orEmpty().mapNotNull(::decodeRecord)

    private fun decodeRecord(record: NdefRecord): String? {
        return NDEFTextRecordCoder.decode(record)
    }
}

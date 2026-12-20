package com.cardarchive.app

import android.nfc.Tag
import android.nfc.tech.IsoDep
import com.github.devnied.emvnfccard.exception.CommunicationException
import com.github.devnied.emvnfccard.parser.EmvTemplate
import com.github.devnied.emvnfccard.parser.IProvider
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

data class ReadResult(
    val number: String,
    val expiry: String,
    val holder: String,
    val scheme: String,
    val product: String,
)

/** Reads the public chip data of a contactless payment card. Never reads the CVV (it isn't on the chip). */
object EmvReader {

    fun read(tag: Tag): ReadResult {
        val isoDep = IsoDep.get(tag) ?: throw IllegalArgumentException("That doesn't look like a payment card.")
        isoDep.use { iso ->
            iso.connect()
            iso.timeout = 5000

            val provider = object : IProvider {
                override fun transceive(command: ByteArray): ByteArray =
                    try {
                        iso.transceive(command)
                    } catch (e: IOException) {
                        throw CommunicationException(e.message)
                    }

                override fun getAt(): ByteArray = iso.historicalBytes ?: iso.hiLayerResponse ?: ByteArray(0)
            }

            val config = EmvTemplate.Config()
                .setContactLess(true)
                .setReadAllAids(true)
                .setReadTransactions(false)
                .setReadCplc(false)
                .setRemoveDefaultParsers(false)
                .setReadAt(true)

            val card = EmvTemplate.Builder()
                .setProvider(provider)
                .setConfig(config)
                .build()
                .readEmvCard()

            val number = card?.cardNumber?.filter { it.isDigit() }.orEmpty()
            if (number.isEmpty()) throw IllegalStateException("Couldn't read the card number. Hold the card still against the back of the phone and try again.")

            val expiry = card.expireDate?.let { SimpleDateFormat("MM/yy", Locale.US).format(it) }.orEmpty()
            val holder = listOfNotNull(card.holderFirstname, card.holderLastname)
                .joinToString(" ")
                .trim()
            val scheme = Card.detectScheme(number).ifBlank { card.type?.getName().orEmpty() }
            // The chip's application label, e.g. "VISA DEBIT" -> "Visa Debit". Rarely includes the bank.
            val product = card.applications
                ?.mapNotNull { it.applicationLabel?.trim() }
                ?.firstOrNull { it.isNotEmpty() }
                ?.lowercase(Locale.ROOT)
                ?.split(Regex("\\s+"))
                ?.joinToString(" ") { word -> word.replaceFirstChar { it.titlecase(Locale.ROOT) } }
                .orEmpty()

            return ReadResult(number, expiry, holder, scheme, product)
        }
    }
}

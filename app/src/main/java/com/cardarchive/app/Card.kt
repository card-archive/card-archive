package com.cardarchive.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Card(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val number: String = "",
    val expiry: String = "",
    val holder: String = "",
    val cvv: String = "",
    val scheme: String = "",
    val note: String = "",
) {
    fun title(): String = label.ifBlank { scheme.ifBlank { "Card" } }

    fun masked(): String = if (number.length >= 4) "•••• " + number.takeLast(4) else number

    fun grouped(): String = number.chunked(4).joinToString(" ")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("number", number)
        .put("expiry", expiry)
        .put("holder", holder)
        .put("cvv", cvv)
        .put("scheme", scheme)
        .put("note", note)

    companion object {
        fun fromJson(o: JSONObject) = Card(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            label = o.optString("label"),
            number = o.optString("number"),
            expiry = o.optString("expiry"),
            holder = o.optString("holder"),
            cvv = o.optString("cvv"),
            scheme = o.optString("scheme"),
            note = o.optString("note"),
        )

        fun listToJson(cards: List<Card>): String =
            JSONArray().apply { cards.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String): List<Card> {
            val array = JSONArray(text)
            return (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }

        /** Standard checksum used by payment card numbers. */
        fun luhnValid(digits: String): Boolean {
            if (digits.length !in 12..19 || digits.any { !it.isDigit() }) return false
            var sum = 0
            digits.reversed().forEachIndexed { i, c ->
                var d = c - '0'
                if (i % 2 == 1) {
                    d *= 2
                    if (d > 9) d -= 9
                }
                sum += d
            }
            return sum % 10 == 0
        }
    }
}

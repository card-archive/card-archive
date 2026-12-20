package com.cardarchive.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Card(
    val id: String = UUID.randomUUID().toString(),
    val owner: String = "",
    val bank: String = "",
    val label: String = "",
    val number: String = "",
    val expiry: String = "",
    val holder: String = "",
    val cvv: String = "",
    val scheme: String = "",
    val rewards: String = "",
    /** yyyy-MM-dd, e.g. when the annual fee renews. */
    val renewal: String = "",
    val note: String = "",
) {
    fun title(): String =
        listOf(bank, label).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { scheme.ifBlank { "Card" } }

    /** First 6 digits: identifies the issuing bank's number range. */
    fun bin(): String = if (number.length >= 6) number.take(6) else ""

    fun masked(): String = if (number.length >= 4) "•••• " + number.takeLast(4) else number

    /** Renewal date for display, e.g. "15 Mar 2027". */
    fun renewalDisplay(): String = runCatching {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(renewal)!!
        java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(date)
    }.getOrDefault(renewal)

    fun grouped(): String = number.chunked(4).joinToString(" ")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("owner", owner)
        .put("bank", bank)
        .put("label", label)
        .put("number", number)
        .put("expiry", expiry)
        .put("holder", holder)
        .put("cvv", cvv)
        .put("scheme", scheme)
        .put("rewards", rewards)
        .put("renewal", renewal)
        .put("note", note)

    companion object {
        val COMMON_REWARDS = listOf(
            "Cashback", "Groceries", "Dining", "Gas", "Travel", "Airline miles",
            "Hotel", "Online shopping", "Streaming", "Points", "No rewards",
        )

        fun fromJson(o: JSONObject) = Card(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            owner = o.optString("owner"),
            bank = o.optString("bank"),
            label = o.optString("label"),
            number = o.optString("number"),
            expiry = o.optString("expiry"),
            holder = o.optString("holder"),
            cvv = o.optString("cvv"),
            scheme = o.optString("scheme"),
            rewards = o.optString("rewards"),
            renewal = o.optString("renewal"),
            note = o.optString("note"),
        )

        fun listToJson(cards: List<Card>): String =
            JSONArray().apply { cards.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String): List<Card> {
            val array = JSONArray(text)
            return (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }

        /** Card network from the number's prefix. */
        fun detectScheme(n: String): String {
            fun prefix(len: Int): Int = if (n.length >= len) n.take(len).toInt() else -1
            return when {
                n.startsWith("4") -> "Visa"
                prefix(2) in 51..55 || prefix(4) in 2221..2720 -> "Mastercard"
                n.startsWith("34") || n.startsWith("37") -> "American Express"
                n.startsWith("6011") || n.startsWith("65") || prefix(3) in 644..649 -> "Discover"
                prefix(4) in 3528..3589 -> "JCB"
                n.startsWith("62") -> "UnionPay"
                n.startsWith("36") || n.startsWith("38") || n.startsWith("39") || prefix(3) in 300..305 -> "Diners Club"
                n.startsWith("50") || prefix(2) in 56..69 -> "Maestro"
                else -> ""
            }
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

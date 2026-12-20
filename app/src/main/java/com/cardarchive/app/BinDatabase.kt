package com.cardarchive.app

import android.content.Context
import java.util.zip.GZIPInputStream

data class BinInfo(
    val bank: String,
    val type: String,
    val level: String,
    val country: String,
)

/**
 * Offline lookup of a card's issuing bank from its first 6 or 8 digits.
 * Data: binlist-data by Ian Nuttall (github.com/iannuttall/binlist-data), CC BY 4.0,
 * reduced to bin / bank / type / level / country in assets/bins.tsv.gz.
 * Results are only ever offered as suggestions.
 */
object BinDatabase {

    @Volatile private var banks: Array<String>? = null
    @Volatile private var entries: HashMap<String, String>? = null

    /** Loads the data in the background so the first lookup is instant. */
    fun preload(context: Context) {
        val app = context.applicationContext
        Thread { runCatching { ensureLoaded(app) } }.start()
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (entries != null) return
        GZIPInputStream(context.assets.open("bins.tsv.gz")).bufferedReader(Charsets.UTF_8).use { reader ->
            val names = ArrayList<String>(12000)
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                names.add(line)
            }
            val map = HashMap<String, String>(220_000)
            while (true) {
                val line = reader.readLine() ?: break
                val tab = line.indexOf('\t')
                if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
            }
            banks = names.toTypedArray()
            entries = map
        }
    }

    fun lookup(context: Context, digits: String): BinInfo? {
        if (digits.length < 6) return null
        runCatching { ensureLoaded(context.applicationContext) }.onFailure { return null }
        val map = entries ?: return null
        val names = banks ?: return null
        for (length in intArrayOf(8, 6)) {
            if (digits.length < length) continue
            val value = map[digits.take(length)] ?: continue
            val parts = value.split('\t')
            val bank = parts.getOrNull(0)?.toIntOrNull()?.let { names.getOrNull(it) } ?: continue
            return BinInfo(
                bank = bank,
                type = parts.getOrNull(1).orEmpty(),
                level = parts.getOrNull(2).orEmpty(),
                country = parts.getOrNull(3).orEmpty(),
            )
        }
        return null
    }
}

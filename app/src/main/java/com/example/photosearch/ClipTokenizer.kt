package com.example.photosearch

/** CLIP byte-level BPE tokenizer (pure Kotlin). */
class ClipTokenizer(private val vocab: Map<String, Int>, merges: List<String>) {
    private val ranks: Map<Pair<String, String>, Int> = merges
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapIndexed { i, line -> line.split(" ").let { (it[0] to it[1]) to i } }
        .toMap()

    private val byteChars: Array<String> = run {
        val printable = (33..126) + (161..172) + (174..255)
        val set = printable.toSet()
        var extra = 0
        Array(256) { b -> (if (b in set) b else 256 + extra++).toChar().toString() }
    }

    private val pattern = Regex("""'s|'t|'re|'ve|'m|'ll|'d|\p{L}+|\p{N}|[^\s\p{L}\p{N}]+""")

    fun encode(text: String): LongArray {
        val ids = mutableListOf<Long>()
        for (m in pattern.findAll(text.lowercase())) {
            val word = m.value.toByteArray(Charsets.UTF_8)
                .joinToString("") { byteChars[it.toInt() and 0xFF] }
            for (piece in bpe(word)) vocab[piece]?.let { ids.add(it.toLong()) }
        }
        // Model limit is 77 tokens including start and end
        return (listOf(START) + ids.take(75) + END).toLongArray()
    }

    private fun bpe(word: String): List<String> {
        val parts = word.map { it.toString() }.toMutableList()
        parts[parts.lastIndex] = parts.last() + "</w>"
        while (parts.size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            for (i in 0 until parts.size - 1) {
                val r = ranks[parts[i] to parts[i + 1]] ?: continue
                if (r < bestRank) { bestRank = r; best = i }
            }
            if (best < 0) break
            parts[best] = parts[best] + parts[best + 1]
            parts.removeAt(best + 1)
        }
        return parts
    }

    companion object {
        const val START = 49406L
        const val END = 49407L
    }
}

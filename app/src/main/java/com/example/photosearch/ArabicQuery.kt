package com.example.photosearch

/**
 * Direct translation for common (including Egyptian colloquial) search words.
 * Returns null when a word is unknown, so the caller can use the general translator.
 */
object ArabicQuery {
    private val all by lazy { colors.keys + things.keys + joiners.keys }

    fun toEnglish(query: String): String? {
        val nouns = mutableListOf<String>()
        var adjectives = mutableListOf<String>()
        val phrases = mutableListOf<String>()
        var join = ""
        fun flush() {
            if (nouns.isEmpty() && adjectives.isEmpty()) return
            phrases.add((join + " " + (adjectives + nouns).joinToString(" ")).trim())
            nouns.clear(); adjectives = mutableListOf(); join = ""
        }
        for (raw in normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            var word = raw
            if (word !in all && word.startsWith("و") && word.length > 2) {
                flush(); join = "and"; word = word.drop(1)
            }
            if (word !in all && word.startsWith("ال")) word = word.drop(2)
            val joiner = joiners[word]
            val color = colors[word]
            val noun = things[word]
            when {
                joiner != null -> { flush(); join = joiner }
                color != null -> adjectives.add(color)
                noun != null -> { if (nouns.isNotEmpty()) flush(); nouns.add(noun) }
                else -> return null
            }
        }
        flush()
        return phrases.joinToString(" ").ifEmpty { null }
    }

    private fun normalize(s: String) = s
        .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
        .replace(Regex("[أإآ]"), "ا")
        .replace('ة', 'ه')
        .replace('ى', 'ي')

    private fun table(vararg entries: Pair<String, String>): Map<String, String> =
        entries.flatMap { (words, english) -> words.split(" ").map { normalize(it) to english } }.toMap()

    private val colors = table(
        "اسود سودا سوداء" to "black", "ابيض بيضا بيضاء" to "white",
        "احمر حمرا حمراء" to "red", "ازرق زرقا زرقاء" to "blue",
        "اخضر خضرا خضراء" to "green", "اصفر صفرا صفراء" to "yellow",
        "بني بنيه" to "brown", "رمادي رصاصي" to "gray", "بمبي وردي" to "pink",
        "برتقالي اورنج" to "orange", "بنفسجي موف" to "purple", "كحلي" to "navy blue",
        "بيج" to "beige"
    )

    private val things = table(
        "بنطلون بنطال" to "pants", "جينز" to "jeans", "قميص" to "shirt", "تيشيرت تيشرت" to "t-shirt",
        "فستان" to "dress", "جزمه حذاء" to "shoes", "كوتشي" to "sneakers", "جاكيت جاكت" to "jacket",
        "بدله" to "suit", "نضاره" to "glasses", "شنطه" to "bag", "ساعه" to "watch",
        "سما سماء" to "sky", "بحر" to "sea", "شط شاطئ" to "beach", "شجره شجر" to "trees",
        "ورد ورده زهور" to "flowers", "جبل" to "mountain", "غروب" to "sunset", "ليل" to "night",
        "عربيه سياره" to "car", "موتوسيكل" to "motorcycle", "عجله دراجه" to "bicycle",
        "قطه قط" to "cat", "كلب" to "dog", "طفل عيل بيبي" to "child", "راجل رجل" to "man",
        "ست امراه" to "woman", "بنت" to "girl", "ولد" to "boy", "ناس" to "people",
        "اكل طعام" to "food", "بيتزا" to "pizza", "قهوه" to "coffee", "تورته" to "cake",
        "بيت منزل" to "house", "اوضه غرفه" to "room", "شارع" to "street", "كرسي" to "chair",
        "ورقه مستند" to "document", "سكرينشوت" to "screenshot", "فرح" to "wedding", "سيلفي" to "selfie"
    )

    private val joiners = table(
        "في" to "in", "علي ع" to "on", "مع" to "with", "جنب بجانب" to "next to",
        "لابس لابسه" to "wearing"
    )
}

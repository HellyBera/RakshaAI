package org.example.rakshaai

/**
 * Undoes a few simple disguises ("0TP", "sh4re", "O.T.P", "s h a r e") for the
 * evidence detector only. The trained classifier still sees the original text.
 *
 * A word is rewritten only when the result is in a small fixed vocabulary, so
 * ordinary codes, amounts and model numbers are left unchanged.
 */
object TextDeobfuscator {

    private val VOCABULARY = setOf(
        "otp", "pin", "upi", "password", "passcode", "cvv", "code", "your",
        "share", "send", "enter", "verify", "tell", "give", "reply", "forward",
        "provide", "bhejo", "batao"
    )

    /** Cyrillic and Greek letters that look like Latin ones. */
    private val LOOKALIKES = mapOf(
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'і' to 'i',
        'ѕ' to 's', 'А' to 'a', 'Е' to 'e', 'О' to 'o', 'Р' to 'p', 'С' to 'c',
        'І' to 'i', 'Ѕ' to 's', 'Т' to 't', 'ο' to 'o', 'Ο' to 'o', 'Ρ' to 'p',
        'Τ' to 't'
    )

    private val INVISIBLE = Regex("[\u00AD\u200B\u200C\u200D\u2060\uFEFF]")

    private const val SEPARATORS = " ._*-"

    /** Single characters separated one by one: "O.T.P", "O. T. P", "s h a r e". */
    private val SPACED = Regex(
        """(?<![\p{L}\p{N}@\$])(?:[\p{L}0-9@\$](?:\. |[ ._*\-])){2,11}""" +
            """[\p{L}0-9@\$](?![\p{L}\p{N}@\$])""" +
            // The last dot of "O.T.P. now" belongs to the word, not the sentence.
            """(?:\.(?= \p{Ll}))?"""
    )

    private val TOKEN = Regex("""[\p{L}0-9@\$]+""")

    fun clean(text: String): String {
        val visible = INVISIBLE.replace(text, "")
        val joined = SPACED.replace(visible) { match ->
            val letters = match.value.filterNot { it in SEPARATORS }
            segment(plain(letters))?.joinToString(" ") ?: match.value
        }
        return TOKEN.replace(joined) { match -> rewrite(match.value) }
    }

    private fun rewrite(token: String): String {
        // Needs at least one real Latin letter, so "5000" or "$5" never change.
        if (token.none { it in 'a'..'z' || it in 'A'..'Z' }) return token
        if (token.lowercase() in VOCABULARY) return token
        return listOf('i', 'l')
            .map { plain(token, one = it) }
            .firstOrNull { it in VOCABULARY } ?: token
    }

    private fun plain(token: String, one: Char = 'i'): String =
        token.map { character ->
            when (character) {
                '0' -> 'o'
                '1' -> one
                '3' -> 'e'
                '4', '@' -> 'a'
                '5', '$' -> 's'
                else -> LOOKALIKES[character] ?: character.lowercaseChar()
            }
        }.joinToString("")

    /** Splits "shareotp" into vocabulary words, or null if that is not possible. */
    private fun segment(letters: String): List<String>? {
        if (letters.isEmpty()) return emptyList()
        for (end in letters.length downTo 3) {
            val word = letters.substring(0, end)
            if (word in VOCABULARY) {
                val rest = segment(letters.substring(end))
                if (rest != null) return listOf(word) + rest
            }
        }
        return null
    }
}

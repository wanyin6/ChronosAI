package com.chronos.ai.school

/** Returns a safely decoded prefix from one JSON string field in a cumulative stream. */
fun streamedJsonString(raw: String, field: String): String {
    val key = raw.indexOf("\"$field\"")
    if (key < 0) return ""
    val colon = raw.indexOf(':', key + field.length + 2)
    if (colon < 0) return ""
    val openingQuote = raw.indexOf('\"', colon + 1)
    if (openingQuote < 0) return ""

    val result = StringBuilder()
    var escaped = false
    var unicodeStarted = false
    var unicodeDigits = StringBuilder()
    for (index in openingQuote + 1 until raw.length) {
        val character = raw[index]
        if (unicodeStarted) {
            if (!character.isHexDigit()) break
            unicodeDigits.append(character)
            if (unicodeDigits.length == 4) {
                result.append(unicodeDigits.toString().toInt(16).toChar())
                unicodeDigits = StringBuilder()
                unicodeStarted = false
            }
            continue
        }
        if (escaped) {
            when (character) {
                'u' -> unicodeStarted = true
                '\\', '\"', '/' -> result.append(character)
                'b' -> result.append('\b')
                'f' -> result.append('\u000C')
                'n' -> result.append('\n')
                'r' -> result.append('\r')
                't' -> result.append('\t')
                else -> break
            }
            escaped = false
        } else when (character) {
            '\\' -> escaped = true
            '\"' -> return result.toString()
            else -> result.append(character)
        }
    }
    return result.toString()
}

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

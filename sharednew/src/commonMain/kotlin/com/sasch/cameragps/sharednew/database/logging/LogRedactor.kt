package com.sasch.cameragps.sharednew.database.logging

/**
 * Masks the device identifiers a log line can carry, so that the in-app log page and the text
 * copied from it never show or hand out a device's address or companion association id.
 *
 * Processing runs in two stages:
 * 1. Protected spans (HTTP(S) URLs, bracketed IPv6 literals, and bare IPv6 literals) are scanned
 *    left-to-right and copied verbatim so IPv6 hextets or URL query/fragment params are never
 *    rewritten.
 * 2. The remaining plain-text slices are redacted in order: first atomic MAC address word chains
 *    (`:` or `-` joined hex pairs, keeping only the last byte), then companion association ids
 *    (`id=123`, `associationId=123`, `association id: 123`).
 */
internal fun redactDeviceIdentifiers(text: String): String {
    if (text.isEmpty()) return text
    val out = StringBuilder(text.length)
    var plainStart = 0
    var i = 0
    while (i < text.length) {
        val protectedEnd = matchProtectedSpanEnd(text, i)
        if (protectedEnd > i) {
            if (i > plainStart) {
                out.append(redactPlainText(text.substring(plainStart, i)))
            }
            out.append(text, i, protectedEnd)
            i = protectedEnd
            plainStart = protectedEnd
        } else {
            i++
        }
    }
    if (plainStart == 0) {
        return redactPlainText(text)
    }
    if (plainStart < text.length) {
        out.append(redactPlainText(text.substring(plainStart)))
    }
    return out.toString()
}

internal fun redactPlainText(text: String): String =
    redactMacAddresses(text)
        .replace(ASSOCIATION_ID) { match -> match.groupValues[1] + MASKED_NUMBER }

private fun matchProtectedSpanEnd(text: String, start: Int): Int {
    val urlEnd = matchHttpUrlEnd(text, start)
    if (urlEnd > start) return urlEnd

    if (text[start] == '[') {
        val bracketedEnd = matchBracketedIpv6End(text, start)
        if (bracketedEnd > start) return bracketedEnd
    }

    return matchBareIpv6End(text, start)
}

private fun matchHttpUrlEnd(text: String, start: Int): Int {
    if (start > 0 && isAsciiAlnum(text[start - 1])) return -1
    val schemeLen = when {
        text.regionMatches(start, "https://", 0, 8, ignoreCase = true) -> 8
        text.regionMatches(start, "http://", 0, 7, ignoreCase = true) -> 7
        else -> return -1
    }
    var pos = start + schemeLen
    if (pos >= text.length) return -1

    if (text[pos] == '[') {
        var close = pos + 1
        while (close < text.length && text[close] != ']' && !text[close].isWhitespace()) {
            close++
        }
        if (close >= text.length || text[close] != ']') return -1
        val body = text.substring(pos + 1, close)
        if (!isIpv6Literal(body, allowAllTwoDigitEightGroup = true)) return -1
        pos = close + 1
    } else {
        val hostStart = pos
        while (pos < text.length && isUrlHostChar(text[pos])) {
            pos++
        }
        if (pos == hostStart) return -1
    }

    if (pos + 1 < text.length && text[pos] == ':' && text[pos + 1] in '0'..'9') {
        pos += 2
        while (pos < text.length && text[pos] in '0'..'9') {
            pos++
        }
    }

    if (pos < text.length && (text[pos] == '/' || text[pos] == '?' || text[pos] == '#')) {
        while (pos < text.length && !text[pos].isWhitespace() && !isUrlDelimiter(text[pos])) {
            pos++
        }
    }

    return pos
}

private fun matchBracketedIpv6End(text: String, start: Int): Int {
    var close = start + 1
    while (close < text.length && text[close] != ']' && !text[close].isWhitespace()) {
        close++
    }
    if (close >= text.length || text[close] != ']') return -1
    val body = text.substring(start + 1, close)
    return if (isIpv6Literal(body, allowAllTwoDigitEightGroup = true)) close + 1 else -1
}

private fun matchBareIpv6End(text: String, start: Int): Int {
    if (start > 0 && isAsciiAlnum(text[start - 1])) return -1
    // Do not start a `::` match when immediately preceded by another `:` (e.g. `error:::1`).
    if (start > 0 &&
        text[start - 1] == ':' &&
        text[start] == ':' &&
        start + 1 < text.length &&
        text[start + 1] == ':'
    ) {
        return -1
    }

    var pos = start
    while (pos < text.length && isIpv6BodyChar(text[pos])) {
        pos++
    }
    if (pos == start) return -1

    // Keep a trailing punctuation colon or period outside, while preserving trailing `::`.
    if (text[pos - 1] == ':') {
        val len = pos - start
        if (len < 2 || text[pos - 2] != ':') {
            pos--
        }
    } else if (text[pos - 1] == '.') {
        pos--
    }
    if (pos == start) return -1

    if (pos + 1 < text.length && text[pos] == '%' && isZoneChar(text[pos + 1])) {
        pos += 2
        while (pos < text.length && isZoneChar(text[pos])) {
            pos++
        }
    }

    if (pos < text.length && isAsciiAlnum(text[pos])) return -1

    val candidate = text.substring(start, pos)
    return if (isIpv6Literal(candidate, allowAllTwoDigitEightGroup = false)) pos else -1
}

internal fun isIpv6Literal(text: String, allowAllTwoDigitEightGroup: Boolean): Boolean {
    val percentIdx = text.indexOf('%')
    val addr: String
    val zone: String?
    if (percentIdx >= 0) {
        addr = text.substring(0, percentIdx)
        zone = text.substring(percentIdx + 1)
        if (zone.isEmpty()) return false
        for (ch in zone) {
            if (!isZoneChar(ch)) return false
        }
    } else {
        addr = text
        zone = null
    }

    if (!addr.contains(':') || addr.contains(":::")) return false

    val doubleColonIdx = addr.indexOf("::")
    val hasDoubleColon = doubleColonIdx >= 0
    if (hasDoubleColon && addr.indexOf("::", doubleColonIdx + 2) >= 0) {
        return false
    }

    val leftSegments: List<String>
    val rightSegments: List<String>
    if (hasDoubleColon) {
        val left = addr.substring(0, doubleColonIdx)
        val right = addr.substring(doubleColonIdx + 2)
        leftSegments = if (left.isEmpty()) emptyList() else left.split(':')
        rightSegments = if (right.isEmpty()) emptyList() else right.split(':')
    } else {
        leftSegments = addr.split(':')
        rightSegments = emptyList()
    }

    var hextetCount = 0
    var hasIpv4 = false
    var allTwoDigit = true

    fun validateSegments(segments: List<String>, allowTrailingIpv4: Boolean): Boolean {
        for (idx in segments.indices) {
            val seg = segments[idx]
            if (seg.isEmpty()) return false
            val isLast = allowTrailingIpv4 && idx == segments.lastIndex
            if (isLast && seg.contains('.')) {
                if (!isValidIpv4(seg)) return false
                hasIpv4 = true
                hextetCount += 2
            } else {
                if (seg.length !in 1..4) return false
                for (ch in seg) {
                    if (!isHexDigit(ch)) return false
                }
                if (seg.length != 2) allTwoDigit = false
                hextetCount += 1
            }
        }
        return true
    }

    if (!validateSegments(leftSegments, allowTrailingIpv4 = !hasDoubleColon)) return false
    if (!validateSegments(rightSegments, allowTrailingIpv4 = hasDoubleColon)) return false

    if (hasDoubleColon) {
        if (hextetCount > 7) return false
    } else {
        if (hextetCount != 8) return false
    }

    if (!allowAllTwoDigitEightGroup && !hasDoubleColon && !hasIpv4 && zone == null && allTwoDigit) {
        return false
    }
    return true
}

private fun isValidIpv4(text: String): Boolean {
    val parts = text.split('.')
    if (parts.size != 4) return false
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return false
        for (ch in part) {
            if (ch !in '0'..'9') return false
        }
        if (part.length > 1 && part[0] == '0') return false
        if (part.toInt() > 255) return false
    }
    return true
}

private fun redactMacAddresses(text: String): String {
    if (text.isEmpty()) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        if (!isAsciiAlnum(text[i])) {
            out.append(text[i])
            i++
            continue
        }

        val leftPrevChar = if (i > 0) text[i - 1] else '\u0000'
        val wordEnd = findAsciiAlnumEnd(text, i)
        if (!isAllHex(text, i, wordEnd)) {
            out.append(text, i, wordEnd)
            i = wordEnd
            continue
        }

        val sep = if (wordEnd < text.length) text[wordEnd] else '\u0000'
        i = when {
            sep == ':' -> scanHexChain(
                text = text,
                firstStart = i,
                firstEnd = wordEnd,
                separator = ':',
                out = out,
                rejectTrailingSeparator = false,
            )

            sep == '-' && leftPrevChar != '-' -> scanHexChain(
                text = text,
                firstStart = i,
                firstEnd = wordEnd,
                separator = '-',
                out = out,
                rejectTrailingSeparator = true,
            )

            else -> {
                out.append(text, i, wordEnd)
                wordEnd
            }
        }
    }
    return out.toString()
}

private fun scanHexChain(
    text: String,
    firstStart: Int,
    firstEnd: Int,
    separator: Char,
    out: StringBuilder,
    rejectTrailingSeparator: Boolean,
): Int {
    var count = 1
    var allTwoDigit = (firstEnd - firstStart) == 2
    var lastStart = firstStart
    var lastEnd = firstEnd
    var scan = firstEnd

    while (scan < text.length && text[scan] == separator) {
        val nextStart = scan + 1
        if (nextStart >= text.length || !isAsciiAlnum(text[nextStart])) break
        val nextEnd = findAsciiAlnumEnd(text, nextStart)
        if (!isAllHex(text, nextStart, nextEnd)) break
        count++
        if ((nextEnd - nextStart) != 2) {
            allTwoDigit = false
        }
        lastStart = nextStart
        lastEnd = nextEnd
        scan = nextEnd
    }

    val blockedByTrailingSep = rejectTrailingSeparator && scan < text.length && text[scan] == separator
    if (!blockedByTrailingSep && count >= 6 && allTwoDigit) {
        repeat(count - 1) {
            out.append(MASKED_PAIR)
            out.append(separator)
        }
        out.append(text, lastStart, lastEnd)
    } else {
        out.append(text, firstStart, scan)
    }
    return scan
}

private fun findAsciiAlnumEnd(text: String, start: Int): Int {
    var pos = start
    while (pos < text.length && isAsciiAlnum(text[pos])) {
        pos++
    }
    return pos
}

private fun isAllHex(text: String, start: Int, end: Int): Boolean {
    for (idx in start until end) {
        if (!isHexDigit(text[idx])) return false
    }
    return true
}

private fun isAsciiAlnum(c: Char): Boolean =
    c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z'

private fun isHexDigit(c: Char): Boolean =
    c in '0'..'9' || c in 'A'..'F' || c in 'a'..'f'

private fun isZoneChar(c: Char): Boolean =
    isAsciiAlnum(c) || c == '.' || c == '_' || c == '~' || c == '-'

private fun isUrlHostChar(c: Char): Boolean =
    isZoneChar(c)

private fun isIpv6BodyChar(c: Char): Boolean =
    isHexDigit(c) || c == ':' || c == '.'

private fun isUrlDelimiter(c: Char): Boolean =
    c in "\"'<>()[],"

/**
 * An association id behind its key. The group keeps the key with its separator and spacing so only
 * the number is replaced; `(?<![?&/#;-])id` excludes URL params and hyphenated keys (`device-id=42`),
 * and the trailing lookahead excludes embedded tokens and UUID prefixes. `-?` covers a negative
 * "no id" sentinel.
 */
private val ASSOCIATION_ID =
    Regex("""(?i)\b(association(?:[\s_]*id)?\s*[=:]\s*|(?<![?&/#;-])id\s*=\s*)-?\d+(?![0-9A-Za-z-])""")

private const val MASKED_PAIR = "••"
private const val MASKED_NUMBER = "•••"

package com.alert360.core.detect

data class KeywordHit(val keyword: String, val matched: String, val weight: Double)

/**
 * Finds police wording in OCR output from a vehicle crop.
 *
 * Text on a moving car is small, slanted and often partly hidden, so OCR
 * output is noisy ("P0LICE", "POLlCE", "SHERIF"). Long keywords tolerate one
 * edit; short ones must match exactly. Weights reflect how specific a word
 * is to law enforcement in the US: POLICE/SHERIFF/TROOPER are decisive,
 * words like PATROL or 911 only support other evidence.
 */
class KeywordMatcher(
    private val keywords: Map<String, Double> = DEFAULT_KEYWORDS,
) {
    fun match(rawText: String): TextEvidence? {
        val normalized = normalize(rawText)
        if (normalized.isBlank()) return null
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        val joined = tokens.joinToString("")
        val hits = mutableListOf<KeywordHit>()
        for ((kw, weight) in keywords) {
            val kwCompact = kw.replace(" ", "")
            val found = when {
                kw.contains(' ') -> joined.contains(kwCompact) || fuzzyContains(joined, kwCompact)
                else -> tokens.firstOrNull { tokenMatches(it, kwCompact) }?.let { true }
                    ?: (kwCompact.length >= 6 && fuzzyContains(joined, kwCompact))
            }
            if (found) hits += KeywordHit(kw, rawText.trim().take(60), weight)
        }
        // A phrase hit (e.g. STATE POLICE) also matches its parts; keep the strongest.
        val pruned = hits.filterNot { h -> hits.any { o -> o !== h && o.keyword.contains(h.keyword) && o.keyword != h.keyword } }
        return if (pruned.isEmpty()) null else TextEvidence(rawText, pruned)
    }

    private fun tokenMatches(token: String, kw: String): Boolean {
        if (token == kw) return true
        if (kw.length < 5) return false
        // Allow plural/possessive endings: SHERIFFS, POLICES (OCR noise), TROOPERS.
        if (token.length > kw.length && token.startsWith(kw) && token.length - kw.length <= 2) return true
        return editDistanceAtMost1(token, kw)
    }

    private fun fuzzyContains(haystack: String, kw: String): Boolean {
        if (kw.length < 6) return false
        for (len in kw.length - 1..kw.length + 1) {
            if (len > haystack.length) continue
            for (start in 0..haystack.length - len) {
                if (editDistanceAtMost1(haystack.substring(start, start + len), kw)) return true
            }
        }
        return false
    }

    companion object {
        val DEFAULT_KEYWORDS: Map<String, Double> = linkedMapOf(
            // Region tuned for Alabama + Tennessee; the generic words cover city
            // police (Huntsville, Florence...) and county sheriffs everywhere.
            "TENNESSEE HIGHWAY PATROL" to 1.0,
            "STATE TROOPER" to 1.0,
            "STATE POLICE" to 1.0,
            "HIGHWAY PATROL" to 1.0,
            "STATE PATROL" to 1.0,
            "POLICE" to 1.0,
            "SHERIFF" to 1.0,
            "TROOPER" to 1.0,
            "DEPUTY" to 0.7,
            // Alabama Law Enforcement Agency: state trooper cars carry "ALEA".
            "ALEA" to 0.9,
            // Tennessee Highway Patrol door shields / rear text.
            "THP" to 0.5,
            "MARSHAL" to 0.6,
            "CONSTABLE" to 0.8,
            "PATROL" to 0.5,
            "K9" to 0.4,
            "911" to 0.3,
        )

        /** Uppercase, map common OCR confusions to letters, keep letters/digits/spaces. */
        fun normalize(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s.uppercase()) {
                sb.append(
                    when (c) {
                        in 'A'..'Z', in '0'..'9' -> c
                        '\n', '\t', ' ', '-', '_', '.', ',', '/' -> ' '
                        else -> ' '
                    },
                )
            }
            // Fix digit/letter confusions only inside words that are mostly letters.
            return sb.toString().split(' ').joinToString(" ") { w ->
                val letters = w.count { it.isLetter() }
                if (w.length >= 4 && letters >= w.length - 2) {
                    w.map { ch ->
                        when (ch) {
                            '0' -> 'O'; '1' -> 'I'; '5' -> 'S'; '8' -> 'B'; '6' -> 'G'; '2' -> 'Z'
                            else -> ch
                        }
                    }.joinToString("")
                } else {
                    w
                }
            }.trim()
        }

        fun editDistanceAtMost1(a: String, b: String): Boolean {
            if (a == b) return true
            val la = a.length; val lb = b.length
            if (kotlin.math.abs(la - lb) > 1) return false
            var i = 0; var j = 0; var edits = 0
            while (i < la && j < lb) {
                if (a[i] == b[j]) { i++; j++; continue }
                if (++edits > 1) return false
                when {
                    la > lb -> i++
                    la < lb -> j++
                    else -> { i++; j++ }
                }
            }
            edits += (la - i) + (lb - j)
            return edits <= 1
        }
    }
}

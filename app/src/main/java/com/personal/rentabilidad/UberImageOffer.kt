package com.personal.rentabilidad

internal data class ImageOffer(val fare: Float, val pickupKm: Float, val rideKm: Float,
    val pickupMin: Float, val rideMin: Float) {
    val totalKm get() = pickupKm + rideKm
    val totalMin get() = pickupMin + rideMin
}

/** Only a single, complete Argentine Uber offer can produce a decision. */
internal object UberImageOffer {
    private val product = Regex("""(?i)^\s*(?:[^a-z\s]{1,3}\s+)?Uber\s*(?:X(?:L)?|Comfort|Black|Flash|Moto|Pet|Green|Priority)\b""")
    private val exclusive = Regex("""(?i)\bexclusiv[oa]\b""")
    private val action = Regex("""(?i)^\s*(?:Aceptar|Seleccionar|Accept)\s*[.!]?\s*$""")
    private val money = Regex("""(?i)^[ \t]*(?:[_•]\s*)?(?:\$\s*)?(\d{1,3}(?:\.\d{3})+(?:,\d{1,2})?|\d+(?:,\d{1,2})?)[ \t]*(?:\n[ \t]*)?ARS(?![ \t]*(?:\n[ \t]*)?/)[ \t]*$""", RegexOption.MULTILINE)
    private const val NUMBER = """\d{1,3}(?:[.,]\d{1,3})?"""
    private const val MIN_UNIT = """min(?:utos?|s)?"""
    private const val DIST_UNIT = """km|metros?|m"""
    private val minuteToken = Regex("""(?i)(?<![\d.,+\-–—])$NUMBER[ \t]*$MIN_UNIT\b""")
    private val distanceToken = Regex("""(?i)(?<![\d.,+\-–—/])$NUMBER[ \t]*(?:$DIST_UNIT)\b""")
    // OCR sometimes splits the minute and kilometre fields, including inside parentheses.
    // Only bind adjacent numeric tokens, never skip an address or join partial frames.
    private val leg = Regex(
        """(?i)(?<![\d.,+\-–—])($NUMBER)[ \t]*($MIN_UNIT)\b\.?(?:[ \t]+(?:de[ \t]+viaje|para[ \t]+llegar|hasta[ \t]+la[ \t]+recogida))?[ \t]*(?:\n[ \t]*)?(?:[·•|,:;/\-–—][ \t]*)?[\[(]?[ \t]*(?:\n[ \t]*)?($NUMBER)[ \t]*($DIST_UNIT)\b(?:[ \t]*[\])])?"""
    )
    private val distanceFirstLeg = Regex(
        """(?i)(?<![\d.,+\-–—/])($NUMBER)[ \t]*($DIST_UNIT)\b[ \t]*(?:[·•|,;/\-–—][ \t]*|[ \t]*\([ \t]*)($NUMBER)[ \t]*($MIN_UNIT)\b\.?(?:[ \t]*\))?"""
    )
    private val rangePrefix = Regex("""\d[ \t]*[-–—+][ \t]*$""")
    private val rate = Regex("""(?i)ARS[ \t]*(?:\n[ \t]*)?/[ \t]*(?:km|h)\b""")
    private data class Leg(val start: Int, val end: Int, val minutes: Float, val km: Float)
    private data class Card(val rows: List<String>, val button: Boolean, val exclusiveBadge: Boolean)

    private fun clean(lines: List<String>) = lines.map {
        it.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
    }.filter(String::isNotEmpty)

    private fun extractCard(lines: List<String>): Card? {
        val rows = clean(lines)
        val header = rows.indices.filter { product.containsMatchIn(rows[it]) }.singleOrNull() ?: return null
        val tail = rows.drop(header + 1)
        val buttons = tail.indices.filter { action.matches(tail[it]) }
        if (buttons.size > 1) return null
        return Card(buttons.singleOrNull()?.let(tail::take) ?: tail, buttons.isNotEmpty(),
            rows.drop(header).take(3).any(exclusive::containsMatchIn))
    }

    private fun rangeAt(text: String, offset: Int): Boolean =
        rangePrefix.containsMatchIn(text.substring((offset - 14).coerceAtLeast(0), offset))

    private fun legs(text: String): List<Leg> {
        val direct = leg.findAll(text).mapNotNull {
            if (rangeAt(text, it.range.first)) return@mapNotNull null
            legFrom(it, it.groupValues[1], it.groupValues[3], it.groupValues[4])
        }.toList()
        // Preserve ordinary, unambiguous time-first offers. Only try the supported
        // reverse order when it can add independent pairs on the same visual line.
        val reverse = distanceFirstLeg.findAll(text).mapNotNull {
            if (rangeAt(text, it.range.first)) return@mapNotNull null
            val candidate = legFrom(it, it.groupValues[3], it.groupValues[1], it.groupValues[2])
                ?: return@mapNotNull null
            candidate.takeUnless { c -> direct.any { d -> c.start <= d.end && c.end >= d.start } }
        }.toList()
        return (direct + reverse).sortedBy(Leg::start)
    }

    private fun legFrom(hit: MatchResult, time: String, distance: String, unit: String): Leg? {
        val minutes = time.replace(',', '.').toFloatOrNull() ?: return null
        val dist = distance.replace(',', '.').toFloatOrNull() ?: return null
        val km = if (unit.equals("km", true)) dist else dist / 1000f
        if (!minutes.isFinite() || minutes <= 0f || !km.isFinite() || km <= 0f) return null
        return Leg(hit.range.first, hit.range.last, minutes, km)
    }

    fun shape(lines: List<String>): ImageReadShape {
        val card = extractCard(lines)
        val rows = card?.rows ?: clean(lines)
        val text = rows.joinToString("\n")
        // Only fixed tokens go to diagnostics. No amounts, original words or addresses.
        val pattern = rows.mapNotNull { row ->
            val tokens = (minuteToken.findAll(row).map { it.range.first to "min" } +
                distanceToken.findAll(row).map { it.range.first to "dist" })
                .sortedBy { it.first }.take(3).map { it.second }.toList()
            tokens.joinToString("+").ifEmpty { null }
        }.take(7).joinToString(" / ")
        return ImageReadShape(card != null, money.findAll(text).count(), legs(text).size,
            minuteToken.findAll(text).count(), distanceToken.findAll(text).count(), pattern)
    }

    fun parse(lines: List<String>): ImageOffer? {
        val card = extractCard(lines) ?: return null
        val fields = card.rows.joinToString("\n")
        val price = money.findAll(fields).singleOrNull() ?: return null
        val fare = price.groupValues[1].replace(".", "").replace(',', '.').toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f } ?: return null
        val afterPrice = fields.substring(price.range.last + 1)
        val route = legs(afterPrice)
        if (route.size != 2) return null
        val rateInsideCard = rate.findAll(afterPrice.substring(0, route[0].start)).count() == 1
        if (!card.button && !rateInsideCard && !card.exclusiveBadge) return null
        return ImageOffer(fare, route[0].km, route[1].km, route[0].minutes, route[1].minutes)
    }
}

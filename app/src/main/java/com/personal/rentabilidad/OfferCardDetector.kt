package com.personal.rentabilidad

/**
 * Oferta anclada o descripción autocontenida de una oferta Uber expuesta por Accesibilidad.
 * El respaldo sin botón no mezcla importes, tiempos y distancias de distintas tarjetas.
 */
internal object OfferCardDetector {
    private val action = Regex(
        """^(?:aceptar|accept|seleccionar|me\s+interesa|confirmar|solicitar)(?:\s+(?:(?:el|la)\s+)?(?:viaje|oferta|solicitud|trip|ride))?(?:\s*,\s*(?:bot[oó]n|button))?[.!]?$""", RegexOption.IGNORE_CASE
    )
    private val uberProduct = Regex(
        """\buber\s*(?:x(?:l)?|comfort|black|flash|moto|pet|green|priority)\b""",
        RegexOption.IGNORE_CASE
    )
    private val exclusive = Regex("""\b(?:viaje|solicitud)\s+exclusiv[oa]\b""", RegexOption.IGNORE_CASE)
    private val excludes = Regex(
        """\b(?:radar\s+de\s+viajes|historial|ganancias|promoci[oó]n|saldo|bonificaci[oó]n)\b""",
        RegexOption.IGNORE_CASE
    )
    private val unitRate = Regex("""/\s*(?:km|h(?:ora)?)\b""", RegexOption.IGNORE_CASE)

    // Formato observado de UberX Exclusiva. No mezclar ventanas ni sumar
    // el indicador de ARS/km, la calificación o importes de zonas del mapa.
    private val exactExclusiveHeader = Regex(
        """\bUber\s*X\s*(?:[·•|,:–-]\s*)?Exclusiva\b""", RegexOption.IGNORE_CASE
    )
    private val currencyFare = Regex(
        """(?<![\d.,])([0-9]+(?:[.,][0-9]+)*)\s*ARS\b(?!\s*/)""", RegexOption.IGNORE_CASE
    )
    private val routeLeg = Regex(
        """(?<![\d.,])(\d+(?:[.,]\d+)?)\s*min(?:uto(?:s)?|s)?\s*\(\s*(\d+(?:[.,]\d+)?)\s*(km|m|metros?)\s*\)""",
        RegexOption.IGNORE_CASE
    )

    private fun normalized(texts: List<String>): String =
        texts.joinToString("\n").replace('\u00a0', ' ').replace('\u202f', ' ')

    private fun parseExclusiveCard(card: String): ParsedTripData? {
        val header = exactExclusiveHeader.find(card) ?: return null
        // Dos encabezados indican más de una tarjeta en la misma ventana.
        if (exactExclusiveHeader.find(card, header.range.last + 1) != null) return null
        val fields = card.substring(header.range.last + 1)
        val fare = currencyFare.findAll(fields)
            .filter { fields.take(it.range.first).trimEnd().lastOrNull() !in listOf('+', '−', '-') }
            .mapNotNull { TripTextParser.parseMoneyAmount(it.groupValues[1]) }
            .filter { it.isFinite() && it > 0f }
            .distinct().take(2).toList().singleOrNull() ?: return null
        val legs = routeLeg.findAll(fields).take(3).mapNotNull { match ->
            val minutes = TripTextParser.parseDecimalNumber(match.groupValues[1]) ?: return@mapNotNull null
            val distance = TripTextParser.parseDecimalNumber(match.groupValues[2]) ?: return@mapNotNull null
            val km = if (match.groupValues[3].equals("km", ignoreCase = true)) distance else distance / 1000f
            if (minutes.isFinite() && km.isFinite() && minutes > 0f && km > 0f) minutes to km else null
        }.toList()
        if (legs.size != 2) return null
        val (pickup, ride) = legs
        return ParsedTripData(fare, pickup.second + ride.second, pickup.first + ride.first, pickup.second)
    }

    fun isAcceptActionText(text: String): Boolean = action.matches(text.trim())
    fun hasOfferHint(texts: List<String>): Boolean =
        exactExclusiveHeader.containsMatchIn(normalized(texts)) || texts.any {
            isAcceptActionText(it) || exclusive.containsMatchIn(it)
        }

    fun detect(texts: List<String>, modal: List<String>, isUber: Boolean): ParsedTripData? {
        if (isUber) {
            val exclusiveCandidates = listOf(modal, texts).map(::normalized)
                .filter(exactExclusiveHeader::containsMatchIn)
            if (exclusiveCandidates.isNotEmpty()) {
                return exclusiveCandidates.firstNotNullOfOrNull(::parseExclusiveCard)
            }
        }
        if (modal.isNotEmpty()) {
            parseAnchored(modal)?.let { return it }
        } else if (texts.any(::isAcceptActionText)) {
            parseAnchored(texts)?.let { return it }
        }
        if (!isUber) return null

        val cards = texts.asSequence()
            .filter { uberProduct.containsMatchIn(it) || exclusive.containsMatchIn(it) }
            .filterNot { excludes.containsMatchIn(it) || unitRate.containsMatchIn(it) }
            .mapNotNull { TripTextParser.parse(listOf(it))?.takeIf { trip -> trip.tieneTiempo } }
            .distinct().take(2).toList()

        return cards.singleOrNull()
    }

    private fun parseAnchored(texts: List<String>): ParsedTripData? =
        TripTextParser.parse(texts) ?: if (texts.any(TripTextParser::containsDistance))
            TripTextParser.parse(listOf(texts.joinToString(" "))) else null
}

package com.macedonga.visor.metaai

fun main() {
    check(validTravelRate("EUR", "AUD", "1.65", "2026-12-29"))
    check(convertTravel("50", "1.65") == "82.50")
    check(convertTravel("0", "1.65") == "0.00")
    for (bad in listOf("", "-1", "NaN", "Infinity", "1e250")) check(convertTravel(bad, "1.65") == null)
    for (bad in listOf("NaN", "Infinity", "0", "-1")) check(!validTravelRate("EUR", "AUD", bad, "2026-12-29"))
    check(!validTravelRate("EUR", "EUR", "1", "2026-12-29"))
    check(validTravelDate("2028-02-29") && !validTravelDate("2026-02-29") && !validTravelDate("2026-04-31"))
    check(!validTravelDate("2026-13-01") && !validTravelDate("2026-00-00"))
    val missing = travelPrompt("Find the station", "", false)
    check("No photo is supplied" in missing && "User-saved itinerary" !in missing && "No live location" in missing)
    val selected = travelPrompt("Translate this", "Train leaves at 10:00", true)
    check("explicitly attached photo" in selected && "Train leaves at 10:00" in selected)
    check(runCatching { travelPrompt("", "", false) }.isFailure)
    check(runCatching { travelPrompt("Translate", "a".repeat(6001), true) }.isFailure)
    println("Travel prompt selection, dated rates and offline conversion passed")
}

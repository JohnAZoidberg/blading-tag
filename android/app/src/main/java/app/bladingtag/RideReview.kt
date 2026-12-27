package app.bladingtag

import org.json.JSONObject

/** Optional self-reports. A missing score is different from a low score. */
data class RideReview(
    val legs: Int? = null,
    val breathing: Int? = null,
    val recovery: Int? = null,
    val before: String = "",
    val during: String = "",
    val fluidMl: Int? = null,
    val temperatureC: Double? = null,
    val comments: String = "",
) {
    init {
        require(listOfNotNull(legs, breathing, recovery).all { it in 1..10 })
        require(fluidMl == null || fluidMl >= 0)
        require(temperatureC == null || temperatureC.isFinite())
    }

    fun writeTo(session: JSONObject) {
        val o = session.optJSONObject("ride_review") ?: JSONObject()
        o.put("leg_fatigue", legs)
        o.put("breathing_difficulty", breathing)
        o.put("morning_recovery", recovery)
        o.put("food_before", before.trim().ifEmpty { null })
        o.put("food_during", during.trim().ifEmpty { null })
        o.put("fluid_ml", fluidMl)
        o.put("temperature_c", temperatureC)
        o.put("comments", comments.trim().ifEmpty { null })
        session.put("ride_review", o.takeIf { it.length() > 0 })
    }

    companion object {
        fun read(session: JSONObject): RideReview {
            val o = session.optJSONObject("ride_review") ?: return RideReview()
            fun score(key: String) = o.optInt(key).takeIf { it in 1..10 }
            return RideReview(score("leg_fatigue"), score("breathing_difficulty"), score("morning_recovery"),
                o.optString("food_before"), o.optString("food_during"),
                o.optInt("fluid_ml", -1).takeIf { it >= 0 },
                o.optDouble("temperature_c", Double.NaN).takeIf { it.isFinite() }, o.optString("comments"))
        }
    }
}

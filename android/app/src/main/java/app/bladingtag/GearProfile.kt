package app.bladingtag

import org.json.JSONArray
import org.json.JSONObject

val ActivityKind.hasProfiles get() = this == ActivityKind.CYCLING || this == ActivityKind.SKATING

/** A value copied into a recording, independent of the editable profile library. */
data class GearProfile(
    val activity: ActivityKind,
    val name: String,
    val circumferenceMm: Int? = null,
    val chainrings: List<Int> = emptyList(),
    val sprockets: List<Int> = emptyList(),
    val diameterMm: Int? = null,
    val wheelsPerSkate: Int? = null,
    val tireSize: String? = null,
    val rearSpeeds: Int? = null,
    val cassetteRange: IntRange? = null,
    val cassetteModel: String? = null,
) {
    init {
        require(activity.hasProfiles && name.isNotBlank()) { "Enter a name." }
        require(circumferenceMm == null || circumferenceMm in 100..5000) { "Enter a circumference of 100–5000 mm." }
        require(rearSpeeds == null || rearSpeeds > 0) { "Enter a positive number of rear speeds." }
        require(rearSpeeds == null || sprockets.isEmpty() || rearSpeeds == sprockets.size) {
            "List each rear sprocket or enter a range like 12–28."
        }
        cassetteRange?.let {
            require(sprockets.isEmpty() && it.first > 0 && it.first < it.last) { "Enter the smaller sprocket first." }
            require(rearSpeeds == null || rearSpeeds in 2..(it.last - it.first + 1)) {
                "Check the rear speed count and cassette range."
            }
        }
        require(diameterMm == null || diameterMm > 0) { "Enter a positive wheel diameter." }
        require(wheelsPerSkate == null || wheelsPerSkate > 0) { "Enter a positive number of wheels per skate." }
    }

    val details get() = listOfNotNull(
        tireSize,
        circumferenceMm?.let { "$it mm circumference" },
        chainrings.takeIf { it.isNotEmpty() }?.let { "${it.joinToString("/")}T front" },
        cassetteModel,
        sprockets.takeIf { it.isNotEmpty() }?.let {
            if (it.size == 1) "${it.single()}T rear" else "${it.min()}–${it.max()}T · ${it.size}-speed"
        },
        cassetteRange?.let { "${it.first}–${it.last}T rear" },
        rearSpeeds?.takeIf { sprockets.isEmpty() }?.let { "$it-speed" },
        wheelsPerSkate?.let { "$it wheels per skate" },
        diameterMm?.let { "$it mm diameter" },
    ).joinToString(" · ")

    fun json() = JSONObject().apply {
        put("activity", activity.key)
        put("name", name)
        if (activity == ActivityKind.CYCLING) {
            put("wheel_circumference_mm", circumferenceMm)
            put("tire_size", tireSize)
            put("rear_speeds", rearSpeeds)
            put("cassette_model", cassetteModel)
            cassetteRange?.let { put("cassette_range", "${it.first}-${it.last}") }
            if (chainrings.isNotEmpty()) put("chainrings", JSONArray(chainrings))
            if (sprockets.isNotEmpty()) put("sprockets", JSONArray(sprockets))
        } else {
            put("wheel_diameter_mm", diameterMm)
            put("wheels_per_skate", wheelsPerSkate)
        }
    }

    companion object {
        fun parse(o: JSONObject): GearProfile {
            fun number(key: String) = if (o.isNull(key)) null else o.getInt(key)
            fun teeth(key: String): List<Int> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return List(a.length()) { a.getInt(it) }
            }
            return GearProfile(ActivityKind.of(o.getString("activity")), o.getString("name"),
                number("wheel_circumference_mm"), teeth("chainrings"), teeth("sprockets"),
                number("wheel_diameter_mm"), number("wheels_per_skate"),
                tireSize = o.optString("tire_size", "").trim().ifEmpty { null },
                rearSpeeds = number("rear_speeds"),
                cassetteModel = o.optString("cassette_model", "").trim().ifEmpty { null },
                cassetteRange = parseRange(o.optString("cassette_range", "")))
        }

        fun parseRange(text: String): IntRange? {
            if (text.isBlank()) return null
            val match = Regex("""(\d+)\s*[-–]\s*(\d+)""").matchEntire(text.trim())
                ?: throw IllegalArgumentException("Enter a range like 12–28.")
            return match.groupValues[1].toInt()..match.groupValues[2].toInt()
        }

        fun parseTeeth(text: String): List<Int> {
            if (text.isBlank()) return emptyList()
            val counts = text.trim().split(Regex("""[,/\s]+""")).map {
                it.toIntOrNull()?.takeIf { n -> n > 0 }
                    ?: throw IllegalArgumentException("List positive tooth counts separated by commas.")
            }
            require(counts.distinct().size == counts.size) { "Each tooth count must be different." }
            return counts
        }
    }
}

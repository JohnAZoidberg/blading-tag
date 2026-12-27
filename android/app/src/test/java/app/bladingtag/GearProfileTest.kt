package app.bladingtag

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GearProfileTest {
    private val bike = GearProfile(ActivityKind.CYCLING, "Road \"A\"", 2130,
        GearProfile.parseTeeth("50/34"), GearProfile.parseTeeth("11, 13, 15 18 22 28"),
        cassetteModel = "Test cassette")
    private val skates = GearProfile(ActivityKind.SKATING, "Urban", diameterMm = 110, wheelsPerSkate = 3)

    @Test fun optionalMeasurementsAndToothCounts() {
        assertEquals(listOf(50, 34), bike.chainrings)
        assertEquals(listOf(11, 13, 15, 18, 22, 28), bike.sprockets)
        assertTrue(GearProfile.parseTeeth("").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { GearProfile.parseTeeth("11-32") }
        assertThrows(IllegalArgumentException::class.java) { GearProfile.parseTeeth("11,0") }
        assertThrows(IllegalArgumentException::class.java) { skates.copy(wheelsPerSkate = 0) }
        assertThrows(IllegalArgumentException::class.java) { bike.copy(circumferenceMm = 20) }
        for (p in listOf(bike, skates, GearProfile(ActivityKind.CYCLING, "Roadbike"))) {
            val meta = SessionMeta("test", 0, 0, emptyList()).apply {
                activity = p.activity
                gear = p.name
                profile = p
            }
            assertEquals(p, SessionJson.parse(meta.toJson()).profile)
        }
    }

    @Test fun partialCassetteDoesNotInventSprocketsOrCircumference() {
        val partial = GearProfile(ActivityKind.CYCLING, "Hybrid", tireSize = "700 × 25C",
            chainrings = listOf(50, 34), rearSpeeds = 10, cassetteRange = GearProfile.parseRange("12–28"))
        val saved = partial.json()
        assertFalse(saved.has("wheel_circumference_mm"))
        assertFalse(saved.has("sprockets"))
        assertEquals("12-28", saved.getString("cassette_range"))
        assertEquals(partial, GearProfile.parse(saved))
        assertThrows(IllegalArgumentException::class.java) { partial.copy(cassetteRange = 28..12) }
        assertThrows(IllegalArgumentException::class.java) { partial.copy(cassetteRange = 12..16) }
        assertThrows(IllegalArgumentException::class.java) { bike.copy(rearSpeeds = 10) }
    }

    @Test fun assignToLegacyRideAndPreserveRecordedWheelCalibration() {
        val dir = Files.createTempDirectory("gear").toFile()
        try {
            val file = File(dir, "session.json")
            file.writeText("""{"activity":"cycling","gear":"Bike","cycling":{"wheel_mm":2105}}""")
            assertNull(SessionJson.read(dir)!!.profile)
            SessionJson.edit(dir, "", emptyMap(), bike.activity, bike.name, bike)
            SessionJson.edit(dir, "updated notes", emptyMap())
            assertEquals(bike, SessionJson.read(dir)!!.profile)
            assertEquals(2105, JSONObject(file.readText()).getJSONObject("cycling").getInt("wheel_mm"))
            SessionJson.edit(dir, "", emptyMap(), skates.activity, skates.name, skates)
            assertEquals(skates, SessionJson.read(dir)!!.profile)
            SessionJson.edit(dir, "", emptyMap(), ActivityKind.WALKING, "Shoes")
            assertFalse(JSONObject(file.readText()).has("gear_profile"))
        } finally {
            dir.deleteRecursively()
        }
    }
}

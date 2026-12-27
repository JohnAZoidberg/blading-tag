package app.bladingtag

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RideReviewTest {
    @Test fun addRecoveryLaterAndClearWithoutChangingOtherMetadata() {
        val dir = Files.createTempDirectory("review").toFile()
        try {
            val file = dir.resolve("session.json")
            file.writeText("""{"activity":"cycling","gear":"Bike","other":true}""")
            assertEquals(RideReview(), SessionJson.read(dir)!!.review)
            val review = RideReview(legs = 8, breathing = 6, before = "Bread", during = "Fruit\nLunch",
                fluidMl = 3000, temperatureC = -1.5, comments = "Steep")
            SessionJson.edit(dir, "ride", emptyMap(), review = review)
            assertEquals(review, SessionJson.read(dir)!!.review)
            SessionJson.edit(dir, "notes only", emptyMap())
            assertEquals(review, SessionJson.read(dir)!!.review)
            SessionJson.edit(dir, "ride", emptyMap(), review = review.copy(recovery = 7))
            assertEquals(review.copy(recovery = 7), SessionJson.read(dir)!!.review)
            SessionJson.edit(dir, "", emptyMap(), review = RideReview())
            val json = JSONObject(file.readText())
            assertFalse(json.has("ride_review"))
            assertTrue(json.getBoolean("other"))
            assertEquals("Bike", json.getString("gear"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun missingValuesStayDistinctFromZero() {
        val json = JSONObject("""{"ride_review":{"unknown":true}}""")
        val review = RideReview(fluidMl = 0, temperatureC = 0.0)
        review.writeTo(json)
        assertEquals(review, RideReview.read(json))
        assertTrue(json.getJSONObject("ride_review").getBoolean("unknown"))
        assertThrows(IllegalArgumentException::class.java) { RideReview(breathing = 11) }
    }
}

package app.weathertrack.core

import app.weathertrack.core.jacket.JacketCalculator
import app.weathertrack.core.openmeteo.OpenMeteoParser
import app.weathertrack.core.util.DropboxAnswers
import app.weathertrack.core.util.SyncWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class DropboxAnswersTest {
    @Test fun onlyADeadSignInEndsIt() {
        assertTrue(DropboxAnswers.signInEnded(400, """{"error": "invalid_grant", "error_description": "refresh token is invalid or revoked"}"""))
        assertFalse(DropboxAnswers.signInEnded(400, """{"error": "invalid_request"}"""))
        assertFalse(DropboxAnswers.signInEnded(429, "too_many_requests"))
        assertFalse(DropboxAnswers.signInEnded(503, "<html>invalid_grant</html>"))
    }

    @Test fun missingFileIsNotAnyConflict() {
        assertTrue(DropboxAnswers.notFound(409, """{"error_summary": "path/not_found/..", "error": {".tag": "path"}}"""))
        assertFalse(DropboxAnswers.notFound(409, """{"error_summary": "path/restricted_content/"}"""))
        assertFalse(DropboxAnswers.notFound(500, "not_found"))
    }
}

class SyncWindowTest {
    private fun at(s: String) = Instant.parse(s).epochSecond
    private fun date(s: Long) = Instant.ofEpochSecond(s).atZone(ZoneOffset.UTC).toLocalDate()

    @Test fun startsOnAWholeDayOrMonth() {
        val last = at("2026-12-20T15:30:00Z")
        assertEquals(at("2026-12-19T00:00:00Z"), SyncWindow.recheckFrom(last, byMonth = false))
        assertEquals(at("2026-12-01T00:00:00Z"), SyncWindow.recheckFrom(last, byMonth = true))
        // Just after a month turns over, last month is still looked at.
        assertEquals(LocalDate.of(2026, 11, 1), date(SyncWindow.recheckFrom(at("2026-12-01T09:00:00Z"), byMonth = true)))
    }

    @Test fun goesBackAsFarAsTheGap() {
        val now = at("2026-12-20T00:00:00Z")
        assertEquals(92, SyncWindow.daysSince(0, now, 7, 92))
        assertEquals(7, SyncWindow.daysSince(now - 86_400, now, 7, 92))
        assertEquals(22, SyncWindow.daysSince(now - 20 * 86_400, now, 7, 92))
        assertEquals(92, SyncWindow.daysSince(now - 400L * 86_400, now, 7, 92))
    }
}

class RainTimesTest {
    // Open-Meteo: rain given at 15:00 fell from 14:00 to 15:00.
    private val t = 1_795_269_600L // on the hour
    private val f = OpenMeteoParser.parseForecast(
        """{"latitude":0,"longitude":0,"timezone":"UTC","utc_offset_seconds":0,
          "minutely_15":{"time":[$t,${t + 900},${t + 1800}],"precipitation":[0.5,0.0,0.3]},
          "hourly":{"time":[$t,${t + 3600},${t + 7200}],"temperature_2m":[15,16,17],"apparent_temperature":[15,16,17],
            "precipitation":[2.0,0.0,1.0],"precipitation_probability":[90,5,60],"wind_gusts_10m":[50,10,20]}}""",
    )

    @Test fun quarterHoursStartWhenTheRainDoes() {
        assertEquals(listOf(t - 900, t, t + 900), f.quarterHourly.map { it.time })
        // At 15 minutes past, the 0.3 mm step (15 to 30 past) is falling now, not in 15 minutes.
        val j = JacketCalculator.evaluate(emptyList(), t + 960, 1, f.quarterHourly)
        assertEquals(t + 900, j.rainStartsAt)
    }

    @Test fun hoursShowTheRainThatIsComing() {
        val s = f.startingHours().hourly
        assertEquals(0.0, s[0].precipitation!!, 1e-9)
        assertEquals(60.0, s[1].precipitationProbability!!, 1e-9)
        assertEquals(20.0, s[1].windGusts!!, 1e-9)
        assertEquals(16.0, s[1].temperature!!, 1e-9) // temperature is a reading at the time itself
        assertNull(s[2].precipitation)
    }

    @Test fun rainAlreadyPastIsNotAReasonForAJacket() {
        val now = t
        assertEquals(90.0, JacketCalculator.evaluate(f.hourly, now, 1).maxRainProbability!!, 1e-9)
        assertEquals(5.0, JacketCalculator.evaluate(f.startingHours().hourly, now, 1).maxRainProbability!!, 1e-9)
    }
}

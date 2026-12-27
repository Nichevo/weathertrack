package app.weathertrack.core

import app.weathertrack.core.comfort.AirPoint
import app.weathertrack.core.comfort.ComfortGap
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.comfort.Feeling
import app.weathertrack.core.comfort.Moisture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfortMapTest {
    private val now = 1_800_000_000L
    private fun tap(kind: Feeling.Kind, t: Double, rh: Double?, i: Int, ago: Long = 10) =
        Feeling(now - ago * 86400 - i * 3600, kind, t, t, 10.0, 0.0, rh)

    @Test fun `dew point and humidity undo each other`() {
        assertEquals(16.0, Moisture.dewPoint(19.0, Moisture.humidity(19.0, 16.0)), 0.01)
        assertEquals(83.0, Moisture.humidity(19.0, 16.0), 1.0)
        assertEquals(100.0, Moisture.humidity(15.0, 16.0), 0.0)
        assertEquals(20.0, Moisture.dewPoint(20.0, 100.0), 0.01)
    }

    @Test fun `a dew point missing from the forecast comes from humidity`() {
        assertEquals(9.3, AirPoint.of(0, 20.0, null, 50.0)!!.dewPoint, 0.1)
        assertEquals(null, AirPoint.of(0, 20.0, null, null))
    }

    @Test fun `without taps the zone is the standard one`() {
        val z = ComfortMap.zone(emptyList(), now)
        assertEquals(ComfortMap.STANDARD, z)
        assertFalse(z.learned)
        // Two taps aren't enough, and old ones don't count.
        val few = (0..1).map { tap(Feeling.Kind.CHILLY, 10.0, 80.0, it) } + (0..5).map { tap(Feeling.Kind.CHILLY, 10.0, 80.0, it, ago = 500) }
        assertEquals(ComfortMap.STANDARD, ComfortMap.zone(few, now))
    }

    @Test fun `chilly and too warm taps move the edges`() {
        val z = ComfortMap.zone(
            listOf(11.0, 12.0, 14.0).mapIndexed { i, t -> tap(Feeling.Kind.CHILLY, t, 70.0, i) } +
                listOf(25.0, 26.0, 28.0).mapIndexed { i, t -> tap(Feeling.Kind.WARM, t, 50.0, 10 + i) }, now)
        assertEquals(13.0, z.coolest, 0.0)
        assertEquals(25.0, z.warmest, 0.0)
        assertTrue(z.coolLearned && z.warmLearned)
        assertFalse(z.muggyLearned)
    }

    @Test fun `too warm on mild moist days lowers the muggy edge, not the warm one`() {
        val z = ComfortMap.zone(listOf(20.0, 21.0, 21.0).mapIndexed { i, t -> tap(Feeling.Kind.WARM, t, 70.0, i) }, now)
        assertEquals(ComfortMap.STANDARD.warmest, z.warmest, 0.0)
        assertTrue(z.muggyLearned)
        assertTrue(z.muggiest in 13.0..15.0)
    }

    @Test fun `taps that contradict each other are ignored`() {
        val z = ComfortMap.zone((0..3).map { tap(Feeling.Kind.CHILLY, 24.0, 40.0, it) }, now)
        assertEquals(ComfortMap.STANDARD.coolest, z.coolest, 0.0)
        assertFalse(z.learned)
    }

    @Test fun `gap and verdict`() {
        val z = ComfortMap.STANDARD
        assertEquals(ComfortGap.IN_ZONE, ComfortMap.gap(AirPoint(0, 20.0, 12.0), z))
        assertEquals(ComfortGap.COOL, ComfortMap.gap(AirPoint(0, 10.0, 9.0), z))
        assertEquals(ComfortGap.WARM_AND_MUGGY, ComfortMap.gap(AirPoint(0, 27.0, 20.0), z))
        val (head, detail) = ComfortMap.verdict(AirPoint(0, 19.0, 17.0), z)
        assertEquals("Muggier than most people like right now", head)
        assertEquals("The temperature is right. The dew point is about 2° too high.", detail)
    }

    @Test fun `a walk in words`() {
        val z = ComfortMap.STANDARD
        val clock = { t: Long -> "${t / 3600}h" }
        fun walk(vararg temps: Double) = temps.mapIndexed { i, t -> AirPoint((6 + i) * 3600L, t, 10.0) }
        assertEquals("comfortable throughout", ComfortMap.stretch(walk(18.0, 19.0), z, clock))
        assertEquals("cool throughout", ComfortMap.stretch(walk(12.0, 13.0), z, clock))
        assertEquals("cool at first, comfortable from 8h", ComfortMap.stretch(walk(12.0, 13.0, 17.0, 18.0), z, clock))
        assertEquals("comfortable until 8h, then warm", ComfortMap.stretch(walk(20.0, 22.0, 25.0), z, clock))
        assertEquals("comfortable for 2 of 3 hours, otherwise warm", ComfortMap.stretch(walk(20.0, 25.0, 20.0), z, clock))
        assertEquals(null, ComfortMap.stretch(emptyList(), z, clock))
    }

    @Test fun `muggy air reaches the dog's limit sooner`() {
        val dry = ComfortMap.temperatureFeeling(24.0, 5.0)
        val muggy = ComfortMap.temperatureFeeling(24.0, 19.0)
        assertTrue(dry > 25 && muggy < 24)
    }
}

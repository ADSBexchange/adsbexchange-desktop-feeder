package com.adsbexchange.feeder.ui

import com.adsbexchange.feeder.data.Aircraft
import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.ReceiverStatusReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The radar's card for the selected aircraft, from readsb's aircraft.json to the words on it. */
class AircraftDetailsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** An aircraft as the radar gets it, from [fields] of its entry in aircraft.json. */
    private fun read(fields: String): Aircraft {
        val paths = FeederPaths(tmp.root)
        paths.jsonDir.mkdirs()
        val now = System.currentTimeMillis() / 1000.0
        paths.aircraftJson.writeText("""{"now":$now,"messages":1,"aircraft":[{"hex":"a1b2c3"$fields}]}""")
        return ReceiverStatusReader(paths).read().aircraft.single()
    }

    /** The card's rows for that aircraft, 12 nm to the north-east. */
    private fun rows(fields: String) =
        details(Blip(read(fields), distanceNm = 12.0, bearingDeg = 45.0)).map { (label, value) -> "$label: $value" }

    @Test
    fun everythingAnAircraftSends() {
        assertEquals(
            listOf("Altitude: 35,000 ft", "Climbing: 1,024 fpm", "Speed: 450 kt", "Track: 090°", "Distance: 12 nm NE",
                "Squawk: 1000", "Signal: -20.5 dBFS"),
            rows(""","alt_baro":35000,"gs":450.2,"track":90.0,"baro_rate":1024,"geom_rate":960,"squawk":"1000",""" +
                """"emergency":"none","category":"A5","rssi":-20.5"""),
        )
    }

    @Test
    fun whatItDoesNotSendIsLeftOut() = assertEquals(listOf("Distance: 12 nm NE"), rows(""))

    @Test
    fun climbingAndDescending() {
        assertTrue("the GPS rate, when it's the only one", "Descending: 1,088 fpm" in rows(""","geom_rate":-1088"""))
        assertEquals("one step of 64 is still level flight", listOf("Distance: 12 nm NE"), rows(""","baro_rate":-64"""))
        assertEquals("a rate left over from the approach",
            listOf("Altitude: on the ground", "Distance: 12 nm NE"), rows(""","alt_baro":"ground","baro_rate":-704"""))
    }

    @Test
    fun theKindOfAircraft() {
        assertEquals("Heavy aircraft", categoryText(read(""","category":"A5"""").category))
        assertNull("it doesn't say", categoryText(read("").category))
        assertNull("A0 says so in as many words", categoryText("A0"))
    }

    @Test
    fun emergencies() {
        assertNull(emergencyText(read(""","squawk":"1200","emergency":"none"""")))
        assertEquals("Minimum fuel", emergencyText(read(""","squawk":"1200","emergency":"minfuel"""")))
        assertEquals("by transponder code alone", "Emergency", emergencyText(read(""","squawk":"7700"""")))
        // Priority for a medical flight isn't an emergency: it's on the card, without the red dot.
        assertNull(emergencyText(read(""","emergency":"lifeguard"""")))
        assertTrue("Priority: medical flight" in rows(""","emergency":"lifeguard""""))
    }
}

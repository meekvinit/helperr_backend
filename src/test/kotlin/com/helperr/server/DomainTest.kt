package com.helperr.server

import com.helperr.server.domain.Category
import com.helperr.server.domain.Geo
import com.helperr.server.domain.LatLng
import com.helperr.server.domain.TaskDerivations
import com.helperr.server.routes.parseDate
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*

class DomainTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    @Test fun haversineAndLabels() {
        val km = Geo.haversineKm(LatLng(12.9716, 77.5946), LatLng(12.9352, 77.6245))
        assertTrue(km in 4.0..6.0, "got $km")
        assertEquals("500 m away", Geo.formatDistanceLabel(0.5))
        assertEquals("4.2 km away", Geo.formatDistanceLabel(4.23))
        assertEquals("15 km away", Geo.formatDistanceLabel(14.6))
    }

    @Test fun resolveCoordinatesFallsBack() {
        assertEquals(LatLng(1.0, 2.0), Geo.resolveCoordinates(1.0, 2.0, "x"))
        assertEquals(Geo.BENGALURU_CENTER, Geo.resolveCoordinates(null, null, "nowhere-land"))
    }

    @Test fun economicsHourlySingle() {
        val e = TaskDerivations.economics("hourly", 400.0, null, 2.0, 1)
        assertEquals("Offered Pay", e.payLabel)
        assertEquals("est. ~2 hrs (₹800)", e.payExtra)
        assertEquals("Send Offer", e.actionLabel)
        assertNull(e.spotsTotal)
    }

    @Test fun economicsFixedMulti() {
        val e = TaskDerivations.economics("fixed", null, 1500.0, 3.0, 3)
        assertEquals("Offered Pay", e.payLabel)
        assertEquals("total ₹1500 for 3 helpers • est. ~3 hrs", e.payExtra)
        assertEquals("/person", e.rateUnit)
        assertEquals("Apply Spot", e.actionLabel)
        assertEquals(3, e.spotsTotal); assertEquals(0, e.spotsFilled)
    }

    @Test fun badges() {
        val cats = listOf(Category("cleaning", "Cleaning", "mop"))
        val b = TaskDerivations.badges("cleaning", "asap", 2, cats)
        assertEquals(3, b.size)
    }

    @Test fun offerMessageMatchesJs() {
        val m = TaskDerivations.offerMessage("hourly", 350.0, 1, 2.5, "Fix tap", "Leaky", "Can come at 5")
        assertEquals("Sent an offer of ₹350/hr • est. ~2.5 hrs = ₹875 for this helper for \"Fix tap\"\n\nTask: Leaky\n\nNote: \"Can come at 5\"", m)
        assertEquals("Sent an offer of an offer for \"T\"", TaskDerivations.offerMessage(null, null, null, null, "T", null, null))
    }

    @Test fun scheduleAndPosted() {
        val i = Instant.parse("2026-09-14T10:00:00Z")
        assertEquals("Sep 14, Mon 3:30 PM", TaskDerivations.scheduleInfo("scheduled", i, ist).toString().substringAfter("\"label\":\"").substringBefore('"'))
        assertEquals("5m ago", TaskDerivations.postedAgo(i.minusSeconds(300), i))
        assertEquals("Priya S.", TaskDerivations.shortName("Priya  Sharma"))
    }

    @Test fun dotEnvParsing() {
        val m = Config.parseDotEnv("# c\nA=1\nexport B = \"two\"\n\nC='x=y'\n")
        assertEquals("1", m["A"]); assertEquals("two", m["B"]); assertEquals("x=y", m["C"])
    }

    @Test fun dateParsing() {
        assertEquals(Instant.parse("2026-01-02T03:04:05Z"), parseDate("2026-01-02T03:04:05Z", ist)!!.toInstant())
        assertEquals(Instant.parse("2026-01-01T18:30:00Z"), parseDate("2026-01-02", ist)!!.toInstant())
        assertNull(parseDate("garbage", ist))
    }

    @Test fun jwtRoundTrip() {
        val a = AuthService("x".repeat(40), emptySet())
        assertEquals("u1", a.verifyToken(a.signToken("u1")))
        assertNull(a.verifyToken("not-a-token"))
        assertNull(AuthService("y".repeat(40), emptySet()).verifyToken(a.signToken("u1")))
    }
}

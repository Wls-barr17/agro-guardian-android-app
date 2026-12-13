package fpv.agroguardian.analyzer

import fpv.agroguardian.data.EventCategory
import fpv.agroguardian.data.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyzerProtocolTest {

    @Test
    fun `parses a complete alert`() {
        val now = System.currentTimeMillis() / 1000.0
        val alert = AnalyzerProtocol.parse(
            """{"type":"alert","id":"a1b2-c3","ts":$now,"category":"PERSON","label":"person","confidence":0.91,
               "severity":"CRITICAL","title":"Persona detectada","description":"Cerca del corral","count":1,
               "lat":6.234,"lon":-72.346,"snapshot":"/api/v1/snapshots/a1b2-c3.jpg"}""",
        ) as AnalyzerMessage.Alert
        assertEquals("a1b2-c3", alert.id)
        assertEquals(EventCategory.PERSON, alert.category)
        assertEquals(Severity.CRITICAL, alert.severity)
        assertEquals(0.91, alert.confidence, 1e-9)
        assertEquals(6.234, alert.latitude!!, 1e-9)
        assertEquals("/api/v1/snapshots/a1b2-c3.jpg", alert.snapshotPath)
    }

    @Test
    fun `parses stats with clamped values`() {
        val stats = AnalyzerProtocol.parse("""{"type":"stats","fps":-5,"inference_ms":31.5,"animals":34,"people":-1,"vehicles":2}""")
            as AnalyzerMessage.Stats
        assertEquals(0.0, stats.fps, 0.0)
        assertEquals(34, stats.animals)
        assertEquals(0, stats.people)
    }

    @Test
    fun `rejects malformed, unknown and oversized messages`() {
        assertNull(AnalyzerProtocol.parse("not json"))
        assertNull(AnalyzerProtocol.parse("""{"type":"shell","cmd":"rm -rf /"}"""))
        assertNull(AnalyzerProtocol.parse("""{"type":"alert","id":"../../etc/passwd"}"""))
        assertNull(AnalyzerProtocol.parse("x".repeat(AnalyzerProtocol.MAX_MESSAGE_CHARS + 1)))
    }

    @Test
    fun `snapshot paths outside the snapshot endpoint are dropped`() {
        val alert = AnalyzerProtocol.parse(
            """{"type":"alert","id":"x1","snapshot":"http://evil.example/steal.jpg"}""",
        ) as AnalyzerMessage.Alert
        assertNull(alert.snapshotPath)
        val traversal = AnalyzerProtocol.parse(
            """{"type":"alert","id":"x2","snapshot":"/api/v1/snapshots/../../admin.jpg"}""",
        ) as AnalyzerMessage.Alert
        assertNull(traversal.snapshotPath)
    }

    @Test
    fun `untrusted text is capped and stripped of control characters`() {
        val alert = AnalyzerProtocol.parse(
            """{"type":"alert","id":"x3","title":"${"A".repeat(500)}","label":"pe\u0000rson","category":"CAPTURE"}""",
        ) as AnalyzerMessage.Alert
        assertEquals(120, alert.title.length)
        assertEquals("person", alert.label)
        // The analyzer cannot create manual-capture events.
        assertEquals(EventCategory.OTHER, alert.category)
    }

    @Test
    fun `implausible timestamps fall back to the phone clock`() {
        val before = System.currentTimeMillis()
        val alert = AnalyzerProtocol.parse("""{"type":"alert","id":"x4","ts":32503680000}""") as AnalyzerMessage.Alert
        assertTrue(alert.timestampMillis >= before)
        assertTrue(alert.timestampMillis < before + 60_000)
    }
}

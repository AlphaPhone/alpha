package ai.alphacompute.nativeapp.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarMeetingLinkTest {

    private fun sampleEvent(
        location: String = "",
        description: String = "",
        conferenceUrl: String? = null,
    ) = CalendarEvent(
        id = "ev-1",
        eventId = "1",
        calendarId = "cal-1",
        calendarName = "Work",
        source = CalendarSource.GOOGLE_CLOUD,
        title = "Design Review",
        description = description,
        location = location,
        startEpochMs = 1_765_400_000_000L,
        endEpochMs = 1_765_403_600_000L,
        conferenceUrl = conferenceUrl,
    )

    @Test
    fun extractsKnownVideoProvidersAcrossConferenceLocationAndDescription() {
        val meet = CalendarMeetingLinkExtractor.extract(
            sampleEvent(location = "Join: https://meet.google.com/abc-defg-hij."),
        )
        assertNotNull(meet)
        assertEquals("https://meet.google.com/abc-defg-hij", meet!!.url)
        assertEquals("Google Meet", meet.providerLabel)

        val zoom = CalendarMeetingLinkExtractor.extract(
            sampleEvent(description = "Zoom link (https://us02web.zoom.us/j/123456789?pwd=xyz)"),
        )
        assertEquals("https://us02web.zoom.us/j/123456789?pwd=xyz", zoom?.url)
        assertEquals("Zoom", zoom?.providerLabel)

        val teams = CalendarMeetingLinkExtractor.extract(
            sampleEvent(description = "https://teams.microsoft.com/l/meetup-join/19%3ameeting"),
        )
        assertEquals("Microsoft Teams", teams?.providerLabel)

        val webex = CalendarMeetingLinkExtractor.extract(
            sampleEvent(location = "https://acme.webex.com/acme/j.php?MTID=123"),
        )
        assertEquals("Webex", webex?.providerLabel)

        val jitsi = CalendarMeetingLinkExtractor.extract(
            sampleEvent(description = "Room: https://meet.jit.si/AlphaStandup"),
        )
        assertEquals("Jitsi Meet", jitsi?.providerLabel)

        val whereby = CalendarMeetingLinkExtractor.extract(
            sampleEvent(description = "https://whereby.com/alpha-team"),
        )
        assertEquals("Whereby", whereby?.providerLabel)
    }

    @Test
    fun rejectsUnsafeSchemesPrivateHostsAndNonMeetingNotesLinks() {
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(location = "http://meet.google.com/abc-defg-hij"),
            ),
        )
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(conferenceUrl = "javascript:alert(1)"),
            ),
        )
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(conferenceUrl = "file:///tmp/meet.html"),
            ),
        )
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(conferenceUrl = "https://127.0.0.1/call"),
            ),
        )
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(conferenceUrl = "https://user:pass@meet.google.com/abc"),
            ),
        )
        assertNull(
            CalendarMeetingLinkExtractor.extract(
                sampleEvent(description = "Agenda doc: https://docs.google.com/document/d/12345"),
            ),
        )

        val explicitConf = CalendarMeetingLinkExtractor.extract(
            sampleEvent(
                conferenceUrl = "https://meet.google.com/aaa-bbbb-ccc",
                location = "https://zoom.us/j/999",
            ),
        )
        assertEquals("https://meet.google.com/aaa-bbbb-ccc", explicitConf?.url)
    }

    @Test
    fun joinsOnlyVerifiedMeetingFieldsAndKeepsProviderTokensIntact() {
        listOf(
            "https://@meet.google.com/join", "https://127.1/call", "https://my.localhost/call",
            "https://[::1]/call", "https://example.org:99999/conf", "text https://example.org/",
        ).forEach { assertNull(it, CalendarMeetingLinkExtractor.extract(sampleEvent(conferenceUrl = it))) }
        listOf("xhttps://meet.google.com/test", "https://zoom.us.example.org/test",
            "bad://host/?next=https://zoom.us/test").forEach {
            assertNull(it, CalendarMeetingLinkExtractor.extract(sampleEvent(description = it)))
        }
        val link = CalendarMeetingLinkExtractor.extract(
            sampleEvent(conferenceUrl = "HTTPS://example.org/x?a=123%2F!"),
        )
        assertEquals("https://example.org/x?a=123%2F!", link?.url)
        assertEquals("Video meeting", link?.providerLabel)
    }

    @Test
    fun parserRespectsReadOnlyAndAttendeeFlagsWithoutBorrowingNestedFields() {
        val event = CalendarSyncJsonParser.parseLifeOpsFeed(
            """{"events":[{
                "metadata":{"id":"wrong", "conferenceUrl":"https://example.org/not-a-join-link"},
                "id":"event-1", "startAt":"2026-12-08T15:00:00Z", "provider":"google",
                "organizer":{"self": false}, "readOnly": true
            }]}""",
        ).single()
        assertEquals("event-1", event.eventId)
        assertEquals(false, event.editable)
        assertEquals(CalendarEvent.DECLINE_CANCELLATION_MODE, event.cancellationMode)
        assertNull(event.conferenceUrl)
        val account = CalendarSyncJsonParser.parseLifeOpsCalendars(
            """{"calendars":[{"id":"cal", "writable": false, "primary": true}]}""",
        ).single()
        assertEquals(false, account.writable)
        assertEquals(true, account.isPrimary)
        assertNull(CalendarSyncJsonParser.parseMutationId("""{"metadata":{"id":"other"}}"""))
    }

    @Test
    fun remoteParserExtractsHangoutLinkAndConferenceDataEntryPoint() {
        val cloudJson = """
            {
              "events": [
                {
                  "id": "g-1",
                  "summary": "Standup",
                  "startAt": "2026-12-11T17:00:00Z",
                  "endAt": "2026-12-11T17:30:00Z",
                  "hangoutLink": "https://meet.google.com/xyz-uvwx-yz"
                },
                {
                  "id": "g-2",
                  "summary": "Partner Call",
                  "startAt": "2026-12-11T18:00:00Z",
                  "endAt": "2026-12-11T18:30:00Z",
                  "conferenceData": {
                    "entryPoints": [
                      {"entryPointType": "phone", "uri": "tel:+14155550100"},
                      {"entryPointType": "video", "uri": "https://us04web.zoom.us/j/987654321"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = CalendarSyncJsonParser.parseGoogleCloudEvents(cloudJson, "you@gmail.example")
        assertEquals(2, parsed.size)
        assertEquals("https://meet.google.com/xyz-uvwx-yz", parsed[0].conferenceUrl)
        assertEquals("Google Meet", CalendarMeetingLinkExtractor.extract(parsed[0])?.providerLabel)
        assertEquals("https://us04web.zoom.us/j/987654321", parsed[1].conferenceUrl)
        assertEquals("Zoom", CalendarMeetingLinkExtractor.extract(parsed[1])?.providerLabel)
    }
}

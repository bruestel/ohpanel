package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** A backup saved without the passwords, restored: the panel's own cameras keep theirs, another address gets none. */
class KeepPasswordsTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val had = json("""{"pages": [
        {"id": "door", "type": "video", "url": "rtsp://cam/1", "user": "a", "password": "x"},
        {"id": "yard", "type": "video", "url": "rtsp://b:y@cam/2"}, {"id": "light", "type": "light"}]}""")

    @Test fun backAsItWas() = assertEquals(had, VideoSource.keepPasswords(VideoSource.withoutPasswords(had), had))

    @Test fun anotherAddressGetsNone() {
        val other = json("""{"pages": [{"id": "door", "type": "video", "url": "rtsp://elsewhere/1", "user": "a"}, {"id": "new", "type": "qr"}]}""")
        assertEquals(other, VideoSource.keepPasswords(other, had))
    }
}

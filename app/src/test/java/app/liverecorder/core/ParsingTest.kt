package app.liverecorder.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ParsingTest {
    @Test fun `finds the account in every kind of link`() {
        for (s in listOf(
            "https://www.tiktok.com/@some.user_1", "https://www.tiktok.com/@some.user_1/live",
            "http://m.tiktok.com/@some.user_1?lang=en", "tiktok.com/@Some.User_1/live?enter_from=x&y=1",
            "@some.user_1", "some.user_1", "  some.user_1\n",
            "Watch this LIVE! https://www.tiktok.com/@some.user_1/live?a=b thanks",
        )) assertEquals(s, Target.User("some.user_1"), LinkParser.parse(s))
        assertEquals(Target.User("abc"), LinkParser.parse("see https://www.tiktok.com/@abc."))
    }

    @Test fun `recognises short links`() {
        assertEquals(Target.ShortLink("https://vm.tiktok.com/ZMabc12/"), LinkParser.parse("Look https://vm.tiktok.com/ZMabc12/ wow"))
        assertEquals(Target.ShortLink("https://www.tiktok.com/t/ZTabc/"), LinkParser.parse("https://www.tiktok.com/t/ZTabc/"))
    }

    @Test fun `rejects things that are not an account`() {
        for (s in listOf("", "   ", "@", "https://www.tiktok.com/", "https://youtube.com/@abc", "two words", "a@b"))
            assertNull(s, LinkParser.parse(s))
    }

    private fun room(status: Int, h264: List<String>, h265: List<String> = emptyList(), user: Int = status): String {
        fun data(names: List<String>, codec: String) = JSONObject().put("pull_data", JSONObject().put("stream_data",
            JSONObject().put("data", JSONObject().apply {
                names.forEach { put(it, JSONObject().put("main", JSONObject().put("flv", "https://x/$codec-$it.flv")
                    .put("sdk_params", JSONObject().put("VCodec", codec).toString()))) }
            }).toString()))
        return JSONObject().put("statusCode", 0).put("data", JSONObject()
            .put("user", JSONObject().put("status", user))
            .put("liveRoom", JSONObject().put("status", status).put("title", "t")
                .put("streamData", data(h264, "h264")).put("hevcStreamData", data(h265, "h265")))).toString()
    }

    @Test fun `picks the best picture and never the sound only stream`() {
        val r = RoomParser.parse(room(2, listOf("ao", "hd"), listOf("ao", "ld", "hd", "sd", "origin"))) as Resolution.Live
        assertEquals(listOf("h265-origin", "h264-hd", "h265-hd", "h265-sd", "h265-ld"),
            r.streams.map { it.url.removePrefix("https://x/").removeSuffix(".flv") })
    }

    @Test fun `understands the other answers`() {
        assertEquals(Resolution.Offline, RoomParser.parse(room(4, listOf("hd"))))
        assertEquals(Resolution.Restricted, RoomParser.parse(room(2, listOf("ao"))))
        assertEquals(Resolution.Restricted, RoomParser.parse(room(2, emptyList())))
        assertEquals(Resolution.NotFound, RoomParser.parse("""{"data":null,"message":"user_not_found","statusCode":19881007}"""))
        for (junk in listOf("", "<html>", "{}", """{"data":null,"statusCode":1}"""))
            assertEquals(junk, Resolution.Failed(Resolution.Reason.REFUSED), RoomParser.parse(junk))
    }

    @Test fun `waits grow then hold, and reset`() {
        val b = Backoff(1, 2, 5)
        assertEquals(listOf(1L, 2L, 5L, 5L), List(4) { b.next() })
        b.reset(); assertEquals(1L, b.next())
    }
}

package com.vishnu.hubproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubProtocolTest {
    private val token = "s3cret-token"

    @Test fun jsonRoundTripAndSortedKeys() {
        val s = Json.write(mapOf("b" to 1, "a" to mapOf("z" to true, "y" to "x\"q"), "c" to listOf(1, 2.5, null)))
        assertEquals("{\"a\":{\"y\":\"x\\\"q\",\"z\":true},\"b\":1,\"c\":[1,2.5,null]}", s)
        val back = Json.parseObject(s)!!
        assertEquals(1L, back["b"])
        assertNull(Json.parseObject("not json"))
    }

    @Test fun validEnvelopeVerifies() {
        val json = Envelope.build(token, Cmd.SWITCH, mapOf("name" to "fan", "on" to true), now = 1_000_000L, id = "abc")
        val seen = mutableSetOf<String>()
        val v = Envelope.verify(token, json, 1_005_000L, seen)
        assertTrue(v is Envelope.Verdict.Ok)
        v as Envelope.Verdict.Ok
        assertEquals(Cmd.SWITCH, v.cmd)
        assertEquals("fan", v.args["name"])
        assertEquals(true, v.args["on"])
    }

    @Test fun wrongTokenReplayAndStaleAreRejected() {
        val json = Envelope.build(token, Cmd.SIREN, mapOf("on" to true), now = 1_000_000L, id = "id1")
        val seen = mutableSetOf<String>()
        assertTrue(Envelope.verify("other", json, 1_000_000L, seen) is Envelope.Verdict.Rejected)
        assertTrue(Envelope.verify(token, json, 1_000_000L + 61_000L, seen) is Envelope.Verdict.Rejected)
        assertTrue(Envelope.verify(token, json, 1_000_500L, seen) is Envelope.Verdict.Ok)
        val again = Envelope.verify(token, json, 1_000_600L, seen)
        assertEquals("replay", (again as Envelope.Verdict.Rejected).reason)
        assertTrue(Envelope.verify("", json, 1_000_000L, mutableSetOf()) is Envelope.Verdict.Rejected)
    }

    @Test fun tamperedArgsRejected() {
        val json = Envelope.build(token, Cmd.SIREN, mapOf("on" to false), now = 5L, id = "t1")
        val tampered = json.replace("\"on\":false", "\"on\":true")
        val v = Envelope.verify(token, tampered, 5L, mutableSetOf())
        assertEquals("bad signature", (v as Envelope.Verdict.Rejected).reason)
    }

    @Test fun statusSignature() {
        val sig = Envelope.statusSig(token, 100L)
        assertTrue(Envelope.verifyStatus(token, 100L, sig, 110L))
        assertFalse(Envelope.verifyStatus(token, 100L, sig, 100L + 120_000L))
        assertFalse(Envelope.verifyStatus(token, 100L, "00", 110L))
    }

    @Test fun statusRoundTrip() {
        val st = HubStatus(87, true, GuardMode.SILENT, false, mapOf("light" to true, "fan" to false), "192.168.1.5", "1.0", 1234L)
        val back = HubStatus.fromMap(Json.parseObject(Json.write(st.toMap()))!!)
        assertEquals(st, back)
        assertTrue(st.isOnline(1234L + 60_000L))
        assertFalse(st.isOnline(1234L + 300_000L))
    }

    @Test fun telegramOwnerOnly() {
        assertTrue(TelegramGuard.isOwner("12345", 12345L))
        assertFalse(TelegramGuard.isOwner("12345", 999L))
        assertFalse(TelegramGuard.isOwner("", 0L))
        assertFalse(TelegramGuard.isOwner("12345", null))
    }

    @Test fun telegramCommands() {
        assertEquals(Cmd.SIREN to mapOf<String, Any?>("on" to true), TelegramGuard.parseCommand("/siren on"))
        assertEquals(Cmd.SIREN to mapOf<String, Any?>("on" to false), TelegramGuard.parseCommand("/siren off"))
        assertEquals(Cmd.CAMERA to mapOf<String, Any?>("which" to "front"), TelegramGuard.parseCommand("/photo front"))
        assertEquals(Cmd.SAY to mapOf<String, Any?>("text" to "chai ready"), TelegramGuard.parseCommand("/say chai ready"))
        assertEquals(Cmd.SWITCH to mapOf<String, Any?>("name" to "fan", "on" to true), TelegramGuard.parseCommand("/on fan@MyBot"))
        assertNull(TelegramGuard.parseCommand("hello"))
        assertNull(TelegramGuard.parseCommand("/on toaster"))
        assertNull(TelegramGuard.parseCommand("/say"))
    }

    @Test fun sealRoundTrip() {
        val sealed = Seal.seal(token, "{\"tg\":\"abc\"}")
        assertEquals("{\"tg\":\"abc\"}", Seal.open(token, sealed))
        assertNull(Seal.open("wrong", sealed))
        assertNull(Seal.open(token, "garbage"))
        assertFalse(sealed.contains("abc"))
    }

    /** Firebase RTDB khaali map/array hata deta hai aur keys sort karta hai: signature phir bhi sahi rehna chahiye. */
    @Test fun survivesFirebaseRoundTrip() {
        val token = "tok123"
        for ((cmd, args) in listOf(
            Cmd.STATUS to emptyMap<String, Any?>(),
            Cmd.SWITCH to mapOf("on" to false, "name" to "fan"),
            Cmd.FILES to mapOf("path" to ""),
            Cmd.SAY to mapOf("text" to "chai \"ready\" है"),
            Cmd.FILE_SEND to mapOf("path" to "DCIM/a b.jpg", "delete" to true),
        )) {
            val sent = Envelope.build(token, cmd, args, 1_000_000L, "id-${cmd.wire}")
            val stored = Json.parseObject(sent)!!.toMutableMap()
            if ((stored["args"] as? Map<*, *>)?.isEmpty() == true) stored.remove("args") // RTDB empty map drop
            val back = Json.write(stored)
            val v = Envelope.verify(token, back, 1_000_000L, mutableSetOf())
            assertTrue("$cmd should verify: $v", v is Envelope.Verdict.Ok)
            assertEquals(cmd, (v as Envelope.Verdict.Ok).cmd)
            assertEquals(args, v.args)
        }
    }

    @Test fun torchCommandParsesAndSignsLikeOthers() {
        assertEquals(Cmd.TORCH, Cmd.fromWire("torch"))
        assertEquals(Cmd.TORCH to mapOf<String, Any?>("on" to true), TelegramGuard.parseCommand("/torch on"))
        assertEquals(Cmd.TORCH to mapOf<String, Any?>("on" to false), TelegramGuard.parseCommand("/torch@MyBot off"))
        val token = "tok"
        val sent = Envelope.build(token, Cmd.TORCH, mapOf("on" to true), 5_000L, "t1")
        val v = Envelope.verify(token, sent, 5_000L, mutableSetOf())
        assertTrue(v is Envelope.Verdict.Ok && v.cmd == Cmd.TORCH)
    }
}

package com.vishnu.hub

import com.vishnu.hubproto.GuardMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceParseTest {
    private fun p(s: String) = VoiceParse.parse(s)

    @Test fun lightOnOff() {
        assertEquals(VoiceIntent.Switch(listOf("light"), true), p("vishnu light on karo"))
        assertEquals(VoiceIntent.Switch(listOf("light"), false), p("hub batti band kar do"))
        assertEquals(VoiceIntent.Switch(listOf("light"), true), p("लाइट चालू करो"))
    }

    @Test fun fanHindi() {
        assertEquals(VoiceIntent.Switch(listOf("fan"), true), p("pankha chalu karo"))
        assertEquals(VoiceIntent.Switch(listOf("fan"), false), p("पंखा बंद करो"))
    }

    @Test fun twoDevicesOneCommand() {
        assertEquals(VoiceIntent.Switch(listOf("light", "fan"), false), p("light aur fan off"))
    }

    @Test fun offWinsOverOn() {
        // "on" ek aur shabd mein hi ho sakta hai; "band" saaf hai
        assertEquals(VoiceIntent.Switch(listOf("cooler"), false), p("cooler band karo"))
    }

    @Test fun missingStateAsks() {
        assertEquals(VoiceIntent.NeedState(listOf("fan")), p("fan"))
    }

    @Test fun allAndGoodNight() {
        assertEquals(VoiceIntent.AllSwitches(false), p("sab band karo"))
        assertEquals(VoiceIntent.GoodNight, p("vishnu good night"))
        assertEquals(VoiceIntent.GoodNight, p("goodnight"))
    }

    @Test fun otherControls() {
        assertEquals(VoiceIntent.Siren(true), p("siren bajao"))
        assertEquals(VoiceIntent.Siren(false), p("siren band"))
        assertEquals(VoiceIntent.Torch(true), p("torch on"))
        assertEquals(VoiceIntent.Photo(true), p("front photo kheencho"))
        assertEquals(VoiceIntent.Photo(false), p("photo lo"))
        assertEquals(VoiceIntent.Status, p("battery status batao"))
        assertEquals(VoiceIntent.Guard(GuardMode.OFF), p("guard off"))
        assertEquals(VoiceIntent.Guard(GuardMode.SIREN), p("guard on"))
    }

    @Test fun wakeOnlyAndNoise() {
        assertEquals(VoiceIntent.WakeOnly, p("vishnu"))
        assertEquals(VoiceIntent.Unknown, p("aaj mausam accha hai"))
        assertEquals(VoiceIntent.Unknown, p(""))
    }

    @Test fun wakeDetection() {
        assertTrue(VoiceParse.stripWake(VoiceParse.tokens("Hey Vishnu, light on")).first)
        assertTrue(!VoiceParse.stripWake(VoiceParse.tokens("light on")).first)
    }
}

package com.vishnu.hub

import com.vishnu.hubproto.GuardMode

/** Room ki awaaz se aayi command ka matlab (Hindi / Hinglish / English). Pure Kotlin: Android ke bina test hota hai. */
sealed class VoiceIntent {
    data class Switch(val names: List<String>, val on: Boolean) : VoiceIntent()
    data class AllSwitches(val on: Boolean) : VoiceIntent()
    data class Siren(val on: Boolean) : VoiceIntent()
    data class Torch(val on: Boolean) : VoiceIntent()
    data class Photo(val front: Boolean) : VoiceIntent()
    data class Guard(val mode: String) : VoiceIntent()
    object Status : VoiceIntent()
    object GoodNight : VoiceIntent()
    /** Sirf "Vishnu" bola: jawab do aur agli command ka intezar karo. */
    object WakeOnly : VoiceIntent()
    /** Device ka naam suna par ON/OFF nahi. */
    data class NeedState(val names: List<String>) : VoiceIntent()
    object Unknown : VoiceIntent()
}

object VoiceParse {
    val WAKE = setOf("vishnu", "vishnoo", "wishnu", "vishnu.", "hub", "hab", "हब", "विष्णु", "विष्णू", "विश्नु")
    private val ON = setOf("on", "chalu", "chaalu", "start", "jala", "jalao", "jalado", "jalaao", "chala", "chalao", "chalado", "kholo", "khol", "ऑन", "चालू", "जला", "जलाओ", "चला", "चलाओ", "खोलो", "शुरू")
    private val OFF = setOf("off", "band", "bandh", "bujha", "bujhao", "bujhado", "stop", "ऑफ", "बंद", "बन्द", "बुझा", "बुझाओ", "रोको", "बन्द")
    private val ALL = setOf("sab", "sabhi", "sare", "saare", "all", "everything", "सब", "सभी", "सारे")
    private val NAMES = mapOf(
        "light" to setOf("light", "lights", "lite", "bulb", "batti", "bijli", "roshni", "tubelight", "tube", "लाइट", "लाईट", "बत्ती", "बल्ब", "रोशनी", "बिजली", "ट्यूबलाइट"),
        "fan" to setOf("fan", "phan", "pankha", "pankhaa", "pankhe", "पंखा", "पंखे", "पँखा", "फैन", "फेन"),
        "night" to setOf("nightlamp", "nightlight", "नाइटलैंप", "नाइट"),
        "cooler" to setOf("cooler", "कूलर", "कुलर"),
    )
    private val SIREN = setOf("siren", "alarm", "सायरन", "अलार्म")
    private val TORCH = setOf("torch", "flashlight", "flash", "टॉर्च", "टार्च", "फ्लैश")
    private val PHOTO = setOf("photo", "pic", "picture", "selfie", "camera", "फोटो", "फ़ोटो", "तस्वीर", "कैमरा")
    private val FRONT = setOf("front", "selfie", "सामने", "फ्रंट")
    private val STATUS = setOf("status", "haal", "battery", "stithi", "स्टेटस", "हाल", "बैटरी", "स्थिति")
    private val GUARD = setOf("guard", "pahra", "pehra", "गार्ड", "पहरा")
    private val SILENT = setOf("silent", "chup", "साइलेंट", "चुप")

    fun tokens(s: String): List<String> =
        s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim().split(' ').filter { it.isNotEmpty() }

    /** Wake word mila? Mile to (true, baaki shabd). */
    fun stripWake(t: List<String>): Pair<Boolean, List<String>> =
        if (t.any { it in WAKE }) true to t.filter { it !in WAKE } else false to t

    fun parse(text: String): VoiceIntent {
        var t = tokens(text)
        val (woke, rest) = stripWake(t)
        t = rest
        if (t.isEmpty()) return if (woke) VoiceIntent.WakeOnly else VoiceIntent.Unknown
        val joined = t.joinToString(" ")
        val on = t.any { it in ON }
        val off = t.any { it in OFF }
        val state: Boolean? = if (off) false else if (on) true else null

        if ("goodnight" in t || "good night" in joined || "gud night" in joined || "शुभ रात्रि" in joined || "सोने" in joined || "sone" in t || "gudnight" in t)
            return VoiceIntent.GoodNight
        if (t.any { it in SIREN }) return VoiceIntent.Siren(state ?: true)
        if (t.any { it in TORCH }) return VoiceIntent.Torch(state ?: true)
        if (t.any { it in GUARD }) {
            return VoiceIntent.Guard(when {
                off -> GuardMode.OFF
                t.any { it in SILENT } -> GuardMode.SILENT
                else -> GuardMode.SIREN
            })
        }
        val found = NAMES.filter { (_, w) -> t.any { it in w } }.keys.toList() +
            (if ("night" in t && "light" !in t && "lamp" in t) listOf("night") else emptyList())
        val names = found.distinct()
        if (names.isNotEmpty()) return if (state == null) VoiceIntent.NeedState(names) else VoiceIntent.Switch(names, state)
        if (t.any { it in ALL } && state != null) return VoiceIntent.AllSwitches(state)
        if (t.any { it in PHOTO }) return VoiceIntent.Photo(t.any { it in FRONT })
        if (t.any { it in STATUS }) return VoiceIntent.Status
        return VoiceIntent.Unknown
    }

    /** Intent ka Hindi jawab (jab kaam ho chuka). */
    fun spokenOk(i: VoiceIntent): String = when (i) {
        is VoiceIntent.Switch -> "${i.names.joinToString(" aur ") { label(it) }} ${if (i.on) "chalu" else "band"} kar diya"
        is VoiceIntent.AllSwitches -> "Sab ${if (i.on) "chalu" else "band"} kar diya"
        is VoiceIntent.Siren -> if (i.on) "Siren chalu" else "Siren band"
        is VoiceIntent.Torch -> if (i.on) "Torch chalu" else "Torch band"
        is VoiceIntent.Photo -> "Photo bhej di"
        is VoiceIntent.Guard -> "Guard ${i.mode}"
        else -> "Theek hai"
    }

    fun label(n: String) = when (n) { "light" -> "Light"; "fan" -> "Pankha"; "night" -> "Night lamp"; "cooler" -> "Cooler"; else -> n }
}

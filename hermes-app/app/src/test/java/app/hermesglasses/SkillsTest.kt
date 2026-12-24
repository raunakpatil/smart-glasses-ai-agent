package app.hermesglasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillsTest {
    private fun all(want: Skill?, vararg said: String) = said.forEach { assertEquals(it, want, Skills.parse(it)) }

    @Test fun looks() = all(Skill.Look, "What am I looking at?", "Hey, what is this?", "Can you read this for me", "What's the best move here?",
        "Idu yenu?", "yenu idu guru", "idanna odi", "swalpa nodi idu yenu anta", "ಇದು ಏನು?", "What kind of plant is this", "What does that sign say? Can you see it",
        "Can you take photos?", "take photo", "Click a picture of this", "ondu photo tegi", "Take a quick photo and tell me", "use the camera", "describe what's in front of me", "ಒಂದು ಫೋಟೋ ತೆಗಿ")

    @Test fun ordinaryQuestionsGoToHermes() = all(null, "What's the weather in Bengaluru?", "Who won the match yesterday", "How do you say goodbye in Kannada",
        "What is the capital of Karnataka", "Tell me a joke", "How long is left on my timer", "What's on TV tonight", "Let's play a game", "Can you play chess with me",
        "What does saaku mean", "Which mode are you in", "", "...")

    @Test fun goodbyes() = all(Skill.Goodbye, "Bye", "Okay bye bye.", "Goodbye Hermes!", "Bye Kish", "Hey Kish, bye bye", "That's all, thanks.", "Sari, bye", "Saaku", "Thank you, bye")

    @Test fun modes() {
        all(Skill.SwitchMode(Mode.Games), "Switch to chess mode", "game mode please")
        all(Skill.SwitchMode(Mode.Translator), "Translator mode", "turn on translation mode")
        all(Skill.SwitchMode(Mode.Assistant), "Go back to normal mode")
    }

    @Test fun timers() {
        all(Skill.Timer(600), "Set a timer for ten minutes", "Set a 10 minute timer", "hattu nimisha timer haaku")
        all(Skill.Timer(5400), "Set a timer for one hour and thirty minutes", "timer for one hour and a half", "Set a timer for 90 minutes")
        all(Skill.Timer(1500), "Set a timer for twenty five minutes")
        all(Skill.Timer(1800), "Set a timer for half an hour")
        all(Skill.CancelTimers, "Cancel my timer", "stop all the timers")
        all(null, "Remind me to call mum")
    }

    @Test fun phoneAndTv() {
        all(Skill.Play("arijit songs"), "Play Arijit songs on YouTube")
        all(Skill.Navigate("lalbagh"), "Take me to Lalbagh")
        all(Skill.Tv(TvAction.VolumeUp, times = 3), "Turn the TV volume up")
        all(Skill.Tv(TvAction.Off), "Turn off the TV", "switch the tv off")
        all(Skill.Tv(TvAction.Play, "kgf trailer"), "Play KGF trailer on the TV", "play kgf trailer on youtube on my tv")
    }

    @Test fun translatorOnlyTranslates() {
        assertNull(Skills.parse("take me to the station", Mode.Translator))
        assertNull(Skills.parse("play something", Mode.Translator))
        assertNull(Skills.parse("idu yenu", Mode.Translator))
        assertEquals(Skill.Look, Skills.parse("read this sign", Mode.Translator))
        assertEquals(Skill.Goodbye, Skills.parse("bye", Mode.Translator))
    }

    @Test fun listensForSoundAlikesSoTheyDontWakeIt() {
        val g = WakeWord.grammar(WakePhrase.Kish)
        assertTrue(g.contains("\"hey kish\"") && g.contains("\"hey kids\"") && g.contains("\"[unk]\""))
        assertFalse(WakeWord.isWake(heard("hey" to 1.0, "kids" to 1.0), "kish"))
    }

    @Test fun videoFramesKeepTheirColours() {
        val i420 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, /* U */ 20, 21, /* V */ 30, 31)
        org.junit.Assert.assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 30, 20, 31, 21), GlassesCamera.toNv21(i420, 4, 2))
    }

    @Test fun codingMode() = all(Skill.SwitchMode(Mode.Coding), "coding mode")

    @Test fun speaksLengths() {
        assertEquals("1 hour 30 minutes", Skills.spoken(5400))
        assertEquals("1 minute 1 second", Skills.spoken(61))
    }

    private fun heard(vararg words: Pair<String, Double>) =
        words.joinToString(",", "{\"result\":[", "]}") { (w, c) -> "{\"word\":\"$w\",\"conf\":$c}" }

    @Test fun wakesOnlyOnTheWholePhrase() {
        assertTrue(WakeWord.isWake(heard("hey" to 1.0, "hermes" to 0.9), "hermes"))
        assertTrue(WakeWord.isWake(heard("[unk]" to 1.0, "ok" to 1.0, "hermes" to 0.5), "hermes"))
        assertFalse(WakeWord.isWake(heard("hermes" to 1.0), "hermes"))
        assertFalse(WakeWord.isWake(heard("hey" to 1.0, "hermes" to 0.2), "hermes"))
        assertFalse(WakeWord.isWake(heard("hey" to 1.0, "[unk]" to 1.0, "hermes" to 1.0), "hermes"))
        assertFalse(WakeWord.isWake("{\"text\":\"\"}", "hermes"))
    }
}

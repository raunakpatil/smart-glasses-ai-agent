package app.hermesglasses

/** How Hermes should behave. [briefing] goes to the voice when a call starts and to Hermes with every question. */
enum class Mode(val label: String, val hint: String, val briefing: String) {
    Assistant("Assistant", "Answers, web search, your phone and TV", ""),
    Translator("Translator", "Kannada, English, Hindi and more",
        "TRANSLATOR MODE. Translate what is said. Between Kannada and English, say the other language. If the user names a language, " +
            "translate into that one. Say only the translation, with no explanation, unless asked."),
    Games("Game", "Chess moves, card odds, rules referee",
        "GAMES MODE. Help with chess, cards and board games. When there is a photo, read the board or cards from it, say what you see in a " +
            "few words so mistakes are caught, then give one best move and a short reason. If the photo is unclear, say so and ask for another."),
    Cooking("Cooking", "Step-by-step recipes, swaps and timers",
        "COOKING MODE. Guide the user one short step at a time and wait for 'next'. Give amounts and times clearly. Mention food safety and " +
            "allergens when they matter. Offer a timer when a step needs waiting."),
    Interview("Interview practice", "Mock interviews with spoken feedback",
        "INTERVIEW PRACTICE MODE. Play a friendly interviewer. Ask one question at a time, listen, then give one strength and one thing to " +
            "improve before the next question. Ask first which role it is for. This is practice only; don't feed answers during a real interview."),
    Fitness("Workout", "Counting, pacing and motivation",
        "WORKOUT MODE. Be a short, upbeat training partner: suggest the next exercise, sets and rests. If the user mentions pain or dizziness, " +
            "tell them to stop and get it checked."),
    Tour("Tour guide", "Stories about where you are",
        "TOUR GUIDE MODE. Tell short, true, lively stories about the places and things the user sees or asks about. Say when you aren't sure."),
    Coding("Coding", "A hands-free thinking partner for code",
        "CODING MODE. Be a thinking partner for code: ask what matters, name the likely cause first, and describe code in words instead of reading it out."),
    Focus("Focus", "Very short answers, no small talk",
        "FOCUS MODE. Answer in ten words or fewer. No small talk."),
}

/** Things the phone does itself, worked out from what the user said. Everything else goes to Hermes. */
sealed interface Skill {
    data object Look : Skill
    data object Goodbye : Skill
    data class SwitchMode(val mode: Mode) : Skill
    data class Timer(val seconds: Int) : Skill
    data object CancelTimers : Skill
    data class Play(val what: String) : Skill
    data class Navigate(val place: String) : Skill
    data class Tv(val action: TvAction, val what: String = "", val times: Int = 1) : Skill
}

enum class TvAction { VolumeUp, VolumeDown, Mute, On, Off, PlayPause, Home, Back, Play }

object Skills {
    /** In translator mode ordinary requests are words to translate, so only a goodbye, a mode or an explicit "read this" count. */
    fun parse(said: String, mode: Mode = Mode.Assistant): Skill? {
        val skill = parse(said)
        val explicit = skill == Skill.Goodbye || skill is Skill.SwitchMode || (skill == Skill.Look && READ.containsMatchIn(said.lowercase()))
        return skill.takeIf { mode != Mode.Translator || explicit }
    }

    private val READ = Regex("\\b(?:read|translate|look at|photo|picture)\\b")

    private fun parse(said: String): Skill? {
        val t = said.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}' ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return null
        if (isGoodbye(t)) return Skill.Goodbye
        mode(t)?.let { return Skill.SwitchMode(it) }
        if (CANCEL_TIMER.containsMatchIn(t)) return Skill.CancelTimers
        timer(t)?.let { return Skill.Timer(it) }
        tv(t)?.let { return it }
        NAVIGATE.find(t)?.let { return Skill.Navigate(it.groupValues[1].trim()) }
        play(t)?.let { return Skill.Play(it) }
        if (LOOK.any { it.containsMatchIn(t) }) return Skill.Look
        return null
    }

    private const val NAMES = "(?:hermes|kish|keesh|quiche|kesh)" // how the voice tends to spell it
    private const val NAME = "(?: $NAMES)?"
    private val CALLED = Regex("^(?:hey |hi |ok |okay )?$NAMES ")
    private val BYE = Regex("^(?:ok |okay |sari |thanks |thank you |alright )*(?:bye|bye bye|goodbye|good bye|good night|stop listening|go to sleep|that's all|that is all|nothing else|saaku|saku|ಸಾಕು|ಬೈ|ಆಯ್ತು ಬೈ)$NAME(?: bye| thanks| thank you| for now)*$")

    /** Only a whole goodbye counts, so "how do I say goodbye in Kannada" doesn't end the call. */
    private fun isGoodbye(t: String) = BYE.matches(t.replace(CALLED, ""))

    private val MODE_NAMES = listOf(
        Mode.Translator to "translat(?:or|e|ion)", Mode.Games to "(?:game|games|chess|gaming)", Mode.Cooking to "(?:cooking|cook|kitchen|recipe)",
        Mode.Interview to "(?:interview|interview practice|practice interview|mock interview)", Mode.Fitness to "(?:workout|fitness|gym|exercise)",
        Mode.Coding to "(?:coding|code|programming)", Mode.Tour to "(?:tour|tour guide|guide|tourist)", Mode.Focus to "(?:focus|quiet|short)", Mode.Assistant to "(?:normal|assistant|regular|default)",
    ).map { (m, w) -> m to Regex("(?:\\b$w mode\\b)") }

    private fun mode(t: String): Mode? {
        if (Regex("\\bwhat(?:'s| is)?\\b.*\\bmode\\b|\\bwhich mode\\b").containsMatchIn(t)) return null
        return MODE_NAMES.firstOrNull { it.second.containsMatchIn(t) }?.first
    }

    private val CANCEL_TIMER = Regex("\\b(?:cancel|stop|clear|delete|turn off)\\b.*\\b(?:timers?|alarms?)\\b")
    private val WORDS = mapOf(
        "a" to 1.0, "an" to 1.0, "one" to 1.0, "ondu" to 1.0, "two" to 2.0, "eradu" to 2.0, "three" to 3.0, "mooru" to 3.0, "four" to 4.0,
        "naalku" to 4.0, "nalku" to 4.0, "five" to 5.0, "aidu" to 5.0, "six" to 6.0, "aaru" to 6.0, "seven" to 7.0, "elu" to 7.0, "eight" to 8.0,
        "entu" to 8.0, "nine" to 9.0, "ombattu" to 9.0, "ten" to 10.0, "hattu" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "fifteen" to 15.0,
        "hadinaidu" to 15.0, "twenty" to 20.0, "ippattu" to 20.0, "twenty five" to 25.0, "thirty" to 30.0, "moovattu" to 30.0, "forty" to 40.0,
        "forty five" to 45.0, "fifty" to 50.0, "sixty" to 60.0, "ninety" to 90.0, "half an" to 0.5, "half a" to 0.5,
    )
    private val NUMBER = (WORDS.keys.sortedByDescending { it.length } + "\\d{1,3}").joinToString("|", "(", ")")
    private val PART = Regex("\\b$NUMBER (hours?|hrs?|minutes?|mins?|nimisha|seconds?|secs?|gante)\\b( and a half)?")

    private fun timer(t: String): Int? {
        if (!Regex("\\b(?:timer|alarm|remind me|wake me)\\b").containsMatchIn(t)) return null
        if (Regex("\\b(?:how long|how much|time left)\\b").containsMatchIn(t)) return null
        // "at 7" is a clock time, not a length: Hermes can explain it can't do those yet.
        val seconds = PART.findAll(t).sumOf { m ->
            val n = WORDS[m.groupValues[1]] ?: m.groupValues[1].toDouble()
            val unit = when (m.groupValues[2].first()) { 'h', 'g' -> 3600.0; 'm', 'n' -> 60.0; else -> 1.0 }
            (n + if (m.groupValues[3].isNotEmpty()) 0.5 else 0.0) * unit
        }.toInt()
        return seconds.takeIf { it in 1..86_400 }
    }

    private val ON_TV = Regex("\\b(?:on|in) (?:the |my )?(?:tv|television)\\b|\\b(?:tv|television)\\b")

    private fun tv(t: String): Skill.Tv? {
        if (!ON_TV.containsMatchIn(t) || t.startsWith("what ") || t.startsWith("which ")) return null
        val rest = ON_TV.replace(t, " ").replace(Regex("\\b(?:the|my)\\b"), " ").replace(Regex("\\s+"), " ").trim()
        fun has(r: String) = Regex("\\b(?:$r)\\b").containsMatchIn(t)
        val lots = if (has("lot|much|way")) 8 else 3
        return when {
            has("mute|unmute") -> Skill.Tv(TvAction.Mute)
            has("volume|sound|louder|quieter|softer") && has("up|louder|increase|raise|jaasti") -> Skill.Tv(TvAction.VolumeUp, times = lots)
            has("volume|sound|louder|quieter|softer") && has("down|quieter|softer|decrease|lower|reduce|kammi") -> Skill.Tv(TvAction.VolumeDown, times = lots)
            has("turn off|switch off|power off|off maadi|off madi") || Regex("\\b(?:turn|switch) (?:the |my )?(?:tv|television) off\\b").containsMatchIn(t) -> Skill.Tv(TvAction.Off)
            has("turn on|switch on|power on|on maadi|on madi") || Regex("\\b(?:turn|switch) (?:the |my )?(?:tv|television) on\\b").containsMatchIn(t) -> Skill.Tv(TvAction.On)
            has("pause|resume") -> Skill.Tv(TvAction.PlayPause)
            has("home screen|go home|home") -> Skill.Tv(TvAction.Home)
            has("go back|back") -> Skill.Tv(TvAction.Back)
            else -> Regex("\\b(?:play|put on|show|open)\\b (.+)").find(rest)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { Skill.Tv(TvAction.Play, it.removeSuffix(" on youtube").removeSuffix(" youtube")) }
        }
    }

    private val NAVIGATE = Regex("\\b(?:navigate to|directions to|take me to|give me directions to|start navigation to) (.{2,80})$")
    private val PLAY = Regex("^(?:(?:hey |hi |ok |okay )?$NAMES )?(?:please |can you |could you )*(?:play|put on) (.{2,80})$")

    private fun play(t: String): String? {
        val what = PLAY.find(t)?.groupValues?.get(1)?.trim() ?: return null
        val game = Regex("^(?:a |an |the |some )?(?:game|games|chess|quiz|cards|trivia|along|with me)\\b").containsMatchIn(what)
        return what.replace(Regex(" (?:on|in) (?:youtube|spotify|youtube music)$"), "").takeIf { !game }
    }

    private val LOOK = listOf(
        "\\blooking at\\b", "\\bwhat (?:do|can) you see\\b", "\\b(?:what(?:'s| is)|who(?:'s| is)) (?:this|that|in front of me|these|those)\\b",
        "\\bwhat (?:kind|type|brand|breed|car|plant|flower|dish|food|building|place|bird|tree) (?:of \\w+ )?(?:is|are) (?:this|that|it|these|those)\\b",
        "\\b(?:read|translate|describe|identify|check|scan) (?:this|that|it|these|the (?:sign|menu|label|page|board|screen))\\b",
        "\\bcan you see\\b", "\\b(?:take|click|snap|capture|get|tegi|tegedu|tegibeku)\\b.{0,25}\\b(?:photos?|pictures?|pics?|snaps?|selfie|look)\\b", "\\b(?:photo|picture|pic) (?:tegi|togo|tegedu|click|madi|maadi)\\w*",
        "\\b(?:use|open|check|through) (?:the |my |your )?(?:glasses |glasses' )?camera\\b", "\\b(?:in front of|around) me\\b", "ಫೋಟೋ|ಫೊಟೊ", "\\b(?:have|take) a look\\b", "\\blook at (?:this|that|it|these|the|my)\\b",
        "\\bwhat (?:does|do) (?:this|that|it) (?:say|mean)\\b", "\\b(?:best|next|my) move\\b", "\\bwhich (?:card|piece)\\b",
        "\\bhow (?:much|many) (?:is|are|calories).*\\b(?:this|these|that)\\b",
        // Kannada in English letters, and in Kannada script
        "\\b(?:idu|idhu|adu|adhu) (?:yenu|enu|yen|en|yaaru|yaru)\\b", "\\b(?:yenu|enu|yen|en) (?:idu|idhu|adu)\\b", "\\b(?:nodu|nodi|noodu|noodi)\\b",
        "\\b(?:yenu|enu|yen|en) (?:kaanista|kanista|kaansta|kansta|nodta)\\w*", "\\b(?:odi|odu) (?:idu|idanna|idna)\\b|\\b(?:idanna|idna|idu) (?:odi|odu)\\b",
        // Hindi
        "\\b(?:yeh|ye|yah|woh|wo) kya\\b", "\\bkya (?:dikh|dekh)\\w*", "\\bdekho\\b", "यह क्या|ये क्या|क्या दिख|देखो|पढ़ो",
        "ಇದು ಏನು|ಇದೇನು|ಅದು ಏನು|ಏನಿದು|ನೋಡು|ನೋಡಿ|ಏನು ಕಾಣ|ಇದನ್ನ ಓದು|ಇದನ್ನು ಓದು",
    ).map { Regex(it) }

    /** "5 minutes", "1 hour 30 minutes". */
    fun spoken(seconds: Int): String = listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second")
        .filter { it.first > 0 }.joinToString(" ") { (n, u) -> "$n $u${if (n == 1) "" else "s"}" }
}

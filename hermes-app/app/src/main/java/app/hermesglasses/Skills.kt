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
    data class Message(val words: String) : Skill
    data class Call(val who: String) : Skill
    data object Book : Skill
    data object Song : Skill
    data class Watch(val what: String) : Skill
    data object StopWatching : Skill
    data object RememberThis : Skill
    data object Recall : Skill
    data class Screen(val act: ScreenAct, val what: String, val where: Where) : Skill
}

enum class TvAction { VolumeUp, VolumeDown, Mute, On, Off, PlayPause, Home, Back, Play, OpenApp, Hdmi, Console }
enum class ScreenAct { Play, Show, Pause, Louder, Quieter, Mute }
enum class Where(val label: String) { Laptop("laptop"), Monitor("monitor"), Both("two screens"), Facing("screen") }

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
        if (STOP_WATCH.containsMatchIn(t)) return Skill.StopWatching
        if (SONG.containsMatchIn(t)) return Skill.Song
        if (RECALL.containsMatchIn(t)) return Skill.Recall
        if (REMEMBER.containsMatchIn(t)) return Skill.RememberThis
        if (WATCH.any { it.containsMatchIn(t) }) return Skill.Watch(said.trim())
        screen(t)?.let { return it }
        tv(t)?.let { return it }
        if (BOOK.containsMatchIn(t)) return Skill.Book
        call(t)?.let { return it }
        message(t, said)?.let { return it }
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

    private const val ASKED = "^(?:(?:hey |hi |ok |okay )?$NAMES )?(?:please |can you |could you |will you )*"
    private val SONG = Regex("\\b(?:what|which|name|yaav|yaava)(?:'s| is)? (?:this |that |the )?(?:song|music|track|tune|haadu|hadu)\\b(?! (?:should|to|do|did|was|were|are|can))|\\bshazam\\b")
    private val RECALL = Regex("\\bwhere (?:did|have|do|had) (?:i|we) .{0,30}\\b(?:leave|left|put|park|parked|keep|kept|see|seen)\\b|\\bwhere(?:'s| is| are) my\\b|" +
        "\\bhave you seen my\\b|\\bwhat did (?:i|you) see\\b|\\belli (?:itte|ittidini|ittidde|bitte|bittidini)\\b")
    private val REMEMBER = Regex("\\bremember (?:this|what you see|what i see|where (?:i|my|the|this))\\b|\\bremember (?:that )?i(?:'m|'ve| am| have)? (?:just )?(?:put|putting|left|leaving|parked|parking|kept|keeping)\\b|" +
        "\\bi(?:'m|'ve| am| have)? (?:just )?(?:parked|parking|leaving my|left my|putting my|put my) .{0,30}\\bhere\\b")
    private val STOP_WATCH = Regex("\\b(?:stop|cancel) (?:watching|looking|the watch)\\b")
    // Only things that can be seen arriving or changing; "tell me when the match starts" is a question for the web.
    private val WATCH = listOf(
        Regex("\\b(?:tell|alert|notify|warn|remind) me (?:when|if|once|as soon as) .{2,80}\\b(?:shows? up|comes?|arrives?|appears?|turns? (?:up|green|red)|is here|gets? here|opens up|lights up)\\b"),
        Regex("\\blet me know (?:when|if|once) .{2,80}\\b(?:shows? up|comes?|arrives?|appears?|turns? (?:up|green|red)|is here|gets? here)\\b"),
        Regex("\\b(?:watch|look out|keep an eye|keep watch|keep a lookout) (?:out )?(?:for|on) .+"),
        Regex("\\b(?:tell|let) me (?:know )?when you see\\b"), Regex("\\bband(?:re|aaga|aga) heli\\b"),
    )
    private val BOOK = Regex(ASKED + "(?:help me )?(?:book|reserve) (?:me |us )?(?:in )?(?:a|an|the|my|some|two|three|four|tickets?|it|that|this|appointment)\\b(?! (?:called|by|about))")

    private fun call(t: String): Skill? {
        val who = Regex(ASKED + "(?:call|phone|ring|dial) (.{2,60})$").find(t)?.groupValues?.get(1)
            ?: Regex("^(.{2,40}?) ?ge (?:call|phone) (?:maadi|madi|maadu|madu|haaki)$").find(t)?.groupValues?.get(1) ?: return null
        val name = who.removeSuffix(" please").removeSuffix(" for me").removeSuffix(" now").trim()
        return if (Regex("^(?:me|it|this|that|you|him|her|them|a|an|back|off)\\b").containsMatchIn(name)) null else Skill.Call(name)
    }

    private fun message(t: String, said: String): Skill? {
        val asked = Regex(ASKED + "(?:text|message|sms|send (?:a |an )?(?:text|message|sms)|(?:tell|ask) (?!me\\b|us\\b|you\\b|a\\b|an\\b|some\\b|more\\b|about\\b|if\\b|what\\b|when\\b|why\\b|how\\b|which\\b|where\\b|who\\b|the (?:time|story|truth|difference|joke)\\b|hermes\\b|google\\b)) ?.{3,}").containsMatchIn(t)
        val kannada = Regex("\\bge (?:message|text|sms) (?:maadi|madi|maadu|kalsi|kalisi|kalsu|haaki)\\b|\\bge heli\\b").containsMatchIn(t)
        return if (asked || kannada) Skill.Message(said.trim()) else null
    }

    private val YES = Regex("^(?:(?:yes|yeah|yep|yup|sure|ok|okay|please|correct|right|perfect|good|great|fine|howdu|haudu|hoon|hu|sari|haan|ಹೌದು|ಸರಿ|send|send it|do it|go ahead|go for it|call|call them|call him|call her|kalsu|kalsi|kalisi|maadi|madi|it|now|that's|that|is|sounds)\\s*)+$")
    private val NO = Regex("^(?:no|nope|nah|don't|do not|cancel|stop|wait|never mind|nevermind|forget it|beda|byada|illa|nahi|ಬೇಡ)\\b")

    /** Only a plain yes counts: "yes but change the time" is an edit, not a go-ahead. */
    fun yesNo(said: String): Boolean? {
        val t = said.lowercase().replace(Regex("[^\\p{L}\\p{M}' ]"), " ").replace(Regex("\\s+"), " ").trim()
        return when {
            NO.containsMatchIn(t) && !isEdit(t) -> false
            YES.matches(t) -> true
            else -> null
        }
    }

    fun isEdit(said: String) = Regex("\\b(?:make it|change|instead|say|add|remove|shorter|longer|nicer|polite|formal|but)\\b").containsMatchIn(said.lowercase())

    private val PC = Regex("\\b(?:on|to|onto|in) (?:the |my |both )?(laptop|computer|pc|desktop|monitor|second screen|big screen|other screen|external screen|displays|screens|both displays|both screens)\\b|\\bon both(?: of)?(?: the| my)? (?:screens|displays)\\b")
    private val FACING = Regex("\\bon (?:this|the|that|my|whichever|whatever) ?screen(?: (?:in front of me|i'm facing|i am facing|i'm looking at|here))?$|\\bon the screen i'm (?:facing|looking at)\\b")

    private fun screen(t: String): Skill.Screen? {
        val pc = PC.find(t)
        val facing = FACING.find(t)
        val found = pc ?: facing ?: Regex("\\b(?:laptop|computer|pc)\\b").find(t)?.takeIf { Regex("\\b(?:volume|pause|resume|mute|louder|quieter)\\b").containsMatchIn(t) } ?: return null
        val where = when {
            "both" in t || "displays" in found.value || "screens" in found.value -> Where.Both
            pc != null && Regex("monitor|second|big|other|external").containsMatchIn(pc.value) -> Where.Monitor
            pc == null && facing != null -> Where.Facing
            else -> Where.Laptop
        }
        val control = when {
            Regex("\\b(?:pause|resume)\\b").containsMatchIn(t) -> ScreenAct.Pause
            Regex("\\b(?:unmute|mute)\\b").containsMatchIn(t) -> ScreenAct.Mute
            Regex("\\b(?:volume|sound)\\b.*\\b(?:up|jaasti)\\b|\\blouder\\b").containsMatchIn(t) -> ScreenAct.Louder
            Regex("\\b(?:volume|sound)\\b.*\\b(?:down|kammi)\\b|\\bquieter\\b").containsMatchIn(t) -> ScreenAct.Quieter
            else -> null
        }
        if (control != null) return Skill.Screen(control, "", if (where == Where.Facing) Where.Laptop else where)
        val rest = t.replace(found.value, " ").replace(Regex("\\s+"), " ").trim()
        val m = Regex(ASKED + "(play|watch|show|open|put on|put|bring up|pull up|find)(?: me)?(?: up)? (.{2,100})$").find(rest) ?: return null
        val what = m.groupValues[2].removeSuffix(" on youtube").trim()
        val play = m.groupValues[1] in listOf("play", "watch") || Regex("\\b(?:video|trailer|song|songs|music)\\b").containsMatchIn(what)
        return Skill.Screen(if (play && where != Where.Both) ScreenAct.Play else ScreenAct.Show, what, where)
    }

    private val PORT = Regex("\\bhdmi ?(1|2|3|4|one|two|to|three|four)\\b")
    private val CONSOLE = Regex("\\b(?:turn on|switch on|switch to|start|open|go to|on maadi|on madi) ?(?:the |my )?(?:ps ?[45]|play ?station(?: [45])?|xbox|console)\\b|\\b(?:ps ?[45]|play ?station|xbox|console) (?:on|on maadi|on madi)$")

    val TV_APPS = mapOf("netflix" to "com.netflix.ninja", "youtube" to "com.google.android.youtube.tv", "prime video" to "com.amazon.amazonvideo.livingroom",
        "prime" to "com.amazon.amazonvideo.livingroom", "disney plus" to "com.disney.disneyplus", "disney" to "com.disney.disneyplus",
        "spotify" to "com.spotify.tv.android", "kayo" to "au.com.kayosports.tv", "stan" to "au.com.stan.and", "hotstar" to "in.startv.hotstar",
        "stremio" to "com.stremio.one", "plex" to "com.plexapp.android", "twitch" to "tv.twitch.android.app")

    private val ON_TV = Regex("\\b(?:on|in) (?:the |my )?(?:tv|television)\\b|\\b(?:tv|television)\\b")

    private fun tv(t: String): Skill.Tv? {
        PORT.find(t)?.let { m ->
            val n = when (m.groupValues[1]) { "1", "one" -> 1; "2", "two", "to" -> 2; "3", "three" -> 3; else -> 4 }
            return Skill.Tv(TvAction.Hdmi, times = n)
        }
        if (CONSOLE.containsMatchIn(t)) return Skill.Tv(TvAction.Console)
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
            TV_APPS.keys.any { Regex("\\b(?:open|start|launch|go to|switch to) (?:the )?$it$").containsMatchIn(rest) } ->
                Skill.Tv(TvAction.OpenApp, TV_APPS.keys.first { rest.endsWith(it) })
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

package com.personal.nova.nlu

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters
import kotlin.math.sqrt

/** Turns a spoken sentence into commands. Plain Kotlin with no Android code, so it is fully unit tested. */
class CommandParser(private val now: () -> LocalDateTime = LocalDateTime::now) {

    /** Handles "turn on the flashlight and open the camera" as two commands. */
    fun parseAll(heard: String): List<Command> {
        val text = clean(heard)
        val whole = parseOne(text)
        // Dictated text may contain "and", so it must never be cut up.
        if (whole is Command.Text || whole is Command.TakeNote || whole is Command.Remind || whole is Command.TypeText ||
            whole is Command.Email) return listOf(whole)
        // "12 and 7" is one sum, not two commands.
        if (whole is Command.Calculate) return listOf(whole)

        for (divider in listOf(" and then ", " then ", " and ")) {
            var at = text.indexOf(divider)
            while (at >= 0) {
                val left = parseOne(text.substring(0, at))
                val right = parseAll(text.substring(at + divider.length))
                if (left !is Command.Unknown && right.none { it is Command.Unknown }) return listOf(left) + right
                at = text.indexOf(divider, at + 1)
            }
        }
        return listOf(whole)
    }

    fun parse(heard: String): Command = parseOne(clean(heard))

    private fun parseOne(text: String): Command {
        if (text.isBlank()) return Command.Unknown(text)
        for (rule in rules) rule(text)?.let { return it }
        return Command.Unknown(text)
    }

    /** Fixes the ways the speech model spells things, and drops politeness. */
    fun clean(heard: String): String {
        var t = heard.lowercase().replace('’', '\'').replace("%", " percent ").replace(Regex("(?<=\\d),(?=\\d{3}\\b)"), "")
        for ((from, to) in writtenTimes) t = t.replace(from, to)
        t = " " + t.replace(Regex("[^\\p{L}\\p{N}'.:+ ]"), " ").replace(Regex("[.](?!\\d)"), " ").replace(Regex("\\s+"), " ") + " "
        for ((from, to) in spellings) t = t.replace(from, to)
        t = t.replace(Regex("\\s+"), " ").trim()
        var before: String
        do {
            before = t
            t = t.replace(leadIn, "").replace(leadOut, "").trim()
        } while (t != before)
        for ((from, to) in soundAlikes) t = t.replace(from, to)
        return t
    }

    private val rules: List<(String) -> Command?> = listOf(
        ::self, ::reminders, ::calendar, ::notes, ::otherMessages, ::messages, ::calls, ::clockTools, ::permissions, ::deviceControls,
        ::notifications, ::toggles, ::screen, ::searchAndPlay, ::webAndMaps, ::facts, ::calculate, ::openThings,
    )

    private fun self(t: String): Command? = when {
        t in setOf("cancel", "never mind", "nevermind", "stop", "nothing", "forget it", "forget about it") -> Command.Cancel
        t.matches(Regex("(stop listening|go to sleep|turn yourself off|stop running|shut yourself down)")) -> Command.StopListening
        t.matches(Regex("(help|help me|what can you do|what can i (say|ask)|what do you do|list( your)? commands)")) -> Command.Help
        t.matches(Regex("(repeat|repeat that|say that again|say it again|what did you say|pardon|come again)")) -> Command.Repeat
        t.matches(Regex("(hello|hi|hey|hello there|good (morning|afternoon|evening))")) -> Command.SmallTalk("Hello! What can I do for you?")
        t.matches(Regex("(thanks|thank you)( very much| so much)?|cheers")) -> Command.SmallTalk("You're welcome.")
        t.matches(Regex("(who|what) are you|what's your name")) ->
            Command.SmallTalk("I'm your assistant. I do phone commands myself, and pass other questions to Claude if you've set that up.")
        t.matches(Regex("how are you( doing)?( today)?")) -> Command.SmallTalk("I'm doing well, and ready to help.")
        t.matches(Regex("are you (there|listening|awake)")) -> Command.SmallTalk("I'm here.")
        else -> null
    }

    private fun calls(t: String): Command? {
        if (t.matches(Regex("(answer|pick up|accept|take)( (it|the (phone|call)|this call|call|phone))?"))) return Command.AnswerCall
        if (t.matches(Regex("(hang up|end|reject|decline|drop|disconnect|finish)( (it|the (phone|call)|this call|call|phone))?"))) return Command.EndCall
        if (t.startsWith("give ") && !t.contains(Regex(" a (call|ring)\\b"))) return null
        val m = Regex("^(?:make a (?:phone )?call|place a call|call|phone|ring|dial|give)(?: to)?(?: (.+))?$").find(t) ?: return null
        var who = m.groupValues[1]
        val onSpeaker = Regex(" on (the )?(loud ?)?speaker( ?phone)?$")
        val speaker = who.contains(onSpeaker)
        who = who.replace(onSpeaker, "").replace(Regex(" a (call|ring)$"), "")
            .replace(Regex("^(up|my|the number|number) "), "")
            .replace(Regex(" (on|at) ((his|her|their|the) )?(mobile|cell|phone|home)( phone| number)?$"), "")
        return Command.Call(who.ifBlank { null }, speaker)
    }

    private fun messages(t: String): Command? {
        val start = Regex(
            "^(?:(?:send|write|shoot)(?: an?| the)? (?:text message|text|message|sms|s m s)(?: to)?|" +
                "(?:send|shoot)(?= .+ an? (?:text|message))|text|message|sms|tell)(?: |$)"
        ).find(t) ?: return null
        if (Regex("^tell (me|us|an?|the (story|joke))\\b").containsMatchIn(t)) return null
        val rest = t.substring(minOf(start.range.last + 1, t.length)).trim().replace(Regex("^(my|the) (?=\\S)"), "")
            .replace(Regex(" an? (?:text message|text|message)\\b"), "")
        if (rest.isBlank()) return Command.Text(null, null)
        val split = Regex("^(.+?) (?:saying that|saying|that says|say that|say|and say|and tell (?:him|her|them)|with the message|that)(?: (.+))?$").find(rest)
        if (split != null) return Command.Text(split.groupValues[1], split.groupValues[2].ifBlank { null })
        return Command.Text(rest, null)
    }

    /** WhatsApp and email are said just like texts, so they are turned into one and read by [messages]. */
    private fun otherMessages(t: String): Command? {
        val whatsApp = when {
            Regex("^(send |write |shoot )?(an? |the )?whatsapp (?=\\S)").containsMatchIn(t) ->
                t.replace(Regex("^(send |write |shoot )?(an? |the )?whatsapp( message| text)?( to)? "), "text ")
            Regex(" (on|via|through|using|with|by|over) whatsapp\\b").containsMatchIn(t) -> t.replace(Regex(" (on|via|through|using|with|by|over) whatsapp\\b"), "")
            else -> null
        }
        if (whatsApp != null) return (messages(whatsApp) as? Command.Text)?.copy(whatsApp = true)
        val email = Regex("^(?:(?:send|write|draft|compose) (?:an? |the )?(?:new )?email|email)(?: to)?(?: (.+))?$").find(t) ?: return null
        // Just "email" is probably the app.
        if (t == "email") return null
        return (messages("text " + email.groupValues[1]) as? Command.Text)?.let { Command.Email(it.target, it.body) }
    }

    private fun calendar(raw: String): Command? {
        val day = "(today|tonight|tomorrow|(?:on |this |next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"
        val ask = Regex("^(?:what's|what is|what do i have|show me|show|read|read me|tell me|check|do i have (?:anything|any events|any meetings|any appointments))(?: what's)?(?: on| in)?(?: my| the)?(?: (?:calendar|schedule|agenda|events|appointments|meetings|plans?))?(?: for| on)?(?: $day)?$")
        ask.find(raw)?.let { m ->
            val named = Regex("\\b(calendar|schedule|agenda|events|appointments|meetings|plans?)\\b").containsMatchIn(raw)
            val asksDay = m.groupValues[1].isNotEmpty() && Regex("^(what do i have|do i have|what's on)\\b").containsMatchIn(raw)
            if (named || asksDay) return Command.Agenda(date(m.groupValues[1]))
        }
        val t = Numbers.digitize(raw)
        val what = Regex("^(?:add|put|save) (.+?) (?:to|in|on|into) (?:my |the )?calendar(?: (?:for |on )?(.+))?$").find(t)?.let { listOf(it.groupValues[1], it.groupValues[2]).filter(String::isNotEmpty).joinToString(" ") }
            ?: Regex("^(?:schedule|book|(?:create|add|make|new) (?:an? |the )?(?:new )?(?:calendar )?(?:event|appointment|meeting)(?: called| for| to)?)(?: (.+))?$").find(t)?.groupValues?.get(1)
            ?: return null
        val named = if (Regex("\\b(meeting|appointment)\\b").containsMatchIn(t) && !Regex("\\b(meeting|appointment)\\b").containsMatchIn(what)) {
            val kind = Regex("\\b(meeting|appointment)\\b").find(t)!!.value
            if (what.startsWith("with ")) "$kind $what" else what
        } else what
        if (named.isBlank()) return Command.AddEvent(null, null)
        val m = Regex("^(.+?) ((?:$day )?at (?:\\d|noon|midnight|half|quarter|midday).*|$day(?: .*)?)$").find(named) ?: return Command.AddEvent(named, null)
        return Command.AddEvent(m.groupValues[1].replace(Regex("^an? "), ""), eventTime(m.groupValues[2]))
    }

    /** Like [Times.moment], but also knows the days of the week. */
    fun eventTime(text: String): LocalDateTime? {
        val day = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b").find(text)?.value ?: return Times.moment(text, now())
        val hm = Times.clock(text.replace(day, "tomorrow"), now()) ?: (9 to 0)
        return date(day).atTime(hm.first, hm.second)
    }

    private fun date(word: String): LocalDate {
        val today = now().toLocalDate()
        val name = word.substringAfterLast(' ')
        return when {
            name == "tomorrow" -> today.plusDays(1)
            name.endsWith("day") && name != "today" -> today.with(TemporalAdjusters.next(DayOfWeek.valueOf(name.uppercase())))
            else -> today
        }
    }

    private fun searchAndPlay(t: String): Command? {
        fun place(name: String) = SearchPlace.entries.firstOrNull { name in it.names }
        val inside = Regex("^(?:search|look|look up|find)(?: on| in)? (?:the )?(.+?) for (.+)$").find(t)
        if (inside != null) place(inside.groupValues[1])?.let { return Command.SearchIn(it, inside.groupValues[2]) }
        val last = Regex("^(?:search for|search|look up|look for|find|find me|show me) (.+) (?:on|in) (?:the )?(.+)$").find(t)
        if (last != null) place(last.groupValues[2])?.let { return Command.SearchIn(it, last.groupValues[1]) }

        val play = Regex("^(?:play|put on|listen to|watch|i want to hear) (?:me )?(?:the (?:song|album|artist|playlist|video|podcast) |some )?(.+?)(?: (?:on|in|with) (youtube music|youtube|spotify|[a-z]+ music|soundcloud|deezer|tidal|pandora))?$").find(t) ?: return null
        val (query, app) = play.destructured
        // "play a game" isn't about music.
        if (Regex("\\bgames?\\b").containsMatchIn(query) && app.isEmpty()) return null
        if (app == "youtube" || (t.startsWith("watch ") && app.isEmpty())) return Command.SearchIn(SearchPlace.YOUTUBE, query)
        return Command.Play(query, app.ifEmpty { null })
    }

    private fun reminders(raw: String): Command? {
        if (raw.matches(Regex("(what are|read|show|list|tell me)( me)?( all)?( of)? ?my reminders|what do i have to do"))) return Command.ListReminders
        if (raw.matches(Regex("(delete|clear|cancel|remove)( all)?( of)?( my| the)? reminders?"))) return Command.ClearReminders
        val t = Numbers.digitize(raw.replace(Regex("^(set|create|make|add) a reminder( (to|for|that))?"), "remind me to"))
        if (!t.startsWith("remind me")) return null
        val rest = t.removePrefix("remind me").trim()
        val whenFirst = Regex("^((?:in|after) .+?|(?:tomorrow |tonight )?at .+?|tomorrow(?: morning)?|tonight) (?:to|that|about) (.+)$").find(rest)
        if (whenFirst != null) {
            Times.moment(whenFirst.groupValues[1], now())?.let { return Command.Remind(whenFirst.groupValues[2], it) }
        }
        val task = rest.replace(Regex("^(to|that|about) ?"), "")
        val whenLast = Regex(
            "^(.+?) ((?:in|after) (?:\\d|an? |half|quarter|a couple).*|" +
                "(?:tomorrow |tonight )?at (?:\\d|noon|midnight|half|quarter|midday).*|tomorrow(?: .*)?|tonight)$"
        ).find(task)
        if (whenLast != null) {
            Times.moment(whenLast.groupValues[2], now())?.let { return Command.Remind(whenLast.groupValues[1], it) }
        }
        return Command.Remind(task.ifBlank { null }, null)
    }

    private fun notes(t: String): Command? {
        if (t.matches(Regex("(read|show|list|what are|tell me)( me)?( all)?( of)?( my| the)? notes"))) return Command.ReadNotes
        if (t.matches(Regex("(delete|clear|erase|remove)( all)?( of)?( my| the)? notes"))) return Command.DeleteNotes
        val m = Regex(
            "^(?:(?:take|make|write|add|create|save) (?:a |down a )?(?:new )?note(?: down)?|note(?: down)?|write down|remember)" +
                "(?: (?:that|to|saying))?(?: (.+))?$"
        ).find(t)
        return m?.let { Command.TakeNote(it.groupValues[1].ifBlank { null }) }
    }

    private fun clockTools(raw: String): Command? {
        val repeats = Regex(" (?:on |for )?(every ?day|daily|(?:every )?week ?days?|(?:every )?weekends?|(?:every|on) (?:(?:mon|tues|wednes|thurs|fri|satur|sun)days?(?: and )?(?:every )?)+)(?= |$)").find(raw)
        if (repeats != null && Regex("\\balarms?\\b|^wake me").containsMatchIn(raw)) {
            val once = clockTools(raw.removeRange(repeats.range)) as? Command.SetAlarm ?: return null
            return once.copy(days = days(repeats.groupValues[1]))
        }
        val t = Numbers.digitize(raw)
        if (Regex("\\btimers?\\b").containsMatchIn(t)) {
            if (Regex("^(cancel|stop|delete|clear|remove|turn off)\\b").containsMatchIn(t)) return Command.CancelTimers
            if (Regex("^(set|start|create|put|make|add|timer|a|an|\\d+)\\b").containsMatchIn(t)) return Command.SetTimer(Times.duration(t))
        }
        if (Regex("^(?:set|start) (?:a )?countdown").containsMatchIn(t)) return Command.SetTimer(Times.duration(t))
        val wake = t.startsWith("wake me")
        if (!wake && !Regex("\\balarms?\\b").containsMatchIn(t)) return null
        if (Regex("^(show|cancel|delete|turn off|remove|clear|stop|what|list|open)\\b").containsMatchIn(t)) return Command.ShowAlarms
        if (!wake && !Regex("^(set|create|add|make|put|alarm|an alarm|new)\\b").containsMatchIn(t)) return null
        if (Regex(" in (?:\\d|an? |half|quarter)").containsMatchIn(t)) Times.duration(t)?.let {
            val at = now().plusSeconds(it.toLong())
            return Command.SetAlarm(at.hour, at.minute)
        }
        val hm = Times.clock(t, now(), morning = wake) ?: return Command.SetAlarm(null)
        return Command.SetAlarm(hm.first, hm.second)
    }

    private fun days(words: String): Set<DayOfWeek> = when {
        Regex("week ?day").containsMatchIn(words) -> DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY
        "weekend" in words -> setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        Regex("every ?day|daily").containsMatchIn(words) -> DayOfWeek.entries.toSet()
        else -> DayOfWeek.entries.filter { it.name.lowercase() in words }.toSet()
    }

    private fun permissions(t: String): Command? {
        val perm = "(camera|microphone|mic|location|gps|contacts?|phone|call|sms|text messages?|messages?|calendar|photos?|pictures?|gallery|files?|storage|media|notifications?)"
        val thing = "(?:the |my |your )?$perm(?: (?:access|permissions?))?"
        val give = "allow|give|grant|let|enable"
        val take = "deny|block|revoke|remove|disable|stop|forbid|take away|don't let|do not let|don't allow|do not allow"
        fun allows(verb: String) = Regex("^($give)$").matches(verb)

        Regex("^(?:which|what) apps? (?:can|have|has|are allowed to|is allowed to|are|is)(?: access(?: to)?| use| see| using)? ?$thing$").find(t)
            ?.let { return Command.WhoCanUse(permission(it.groupValues[1])) }
        Regex("^who (?:can|has)(?: access(?: to)?| use| see) $thing$").find(t)?.let { return Command.WhoCanUse(permission(it.groupValues[1])) }

        // "stop instagram from using my camera", "let maps use my location"
        Regex("^($take|$give) (.+?)(?: from)? (?:using|use|accessing|access to|access|seeing|see|reading|read|sending|send|to use|to access) $thing$").find(t)
            ?.let { return Command.ChangePermission(it.groupValues[2], permission(it.groupValues[3]), allows(it.groupValues[1])) }
        // "revoke camera access for instagram", "give the microphone permission to zoom"
        Regex("^($take|$give) (?:the |my )?$perm (?:access|permissions?) (?:for|from|to|of|on) (.+)$").find(t)
            ?.let { return Command.ChangePermission(it.groupValues[3], permission(it.groupValues[2]), allows(it.groupValues[1])) }
        // "give instagram camera permission", "block facebook's location access"
        Regex("^($take|$give) (.+?)(?:'s)? (?:the |my )?$perm (?:access|permissions?)$").find(t)
            ?.let { return Command.ChangePermission(it.groupValues[2], permission(it.groupValues[3]), allows(it.groupValues[1])) }

        if (!t.contains("permission")) return null
        val show = "(?:open|show me|show|change|manage|check|edit|go to)"
        Regex("^(?:what|which) permissions? (?:does|do|did|has|have) (.+?)(?: have| got| use)?$").find(t)?.let { return Command.ListPermissions(it.groupValues[1]) }
        Regex("^$show(?: the| my)? permissions?(?: settings)? (?:for|of|on) (.+)$").find(t)?.let { return Command.ShowPermissions(it.groupValues[1]) }
        if (Regex("^$show(?: the| my)?(?: app)? permissions?(?: (?:manager|settings|control))?$").matches(t)) return Command.ShowPermissions(null)
        Regex("^$show (.+?)(?:'s)? permissions?(?: settings)?$").find(t)?.let { return Command.ShowPermissions(it.groupValues[1]) }
        return null
    }

    private fun permission(word: String): AppPermission = when {
        word == "camera" -> AppPermission.CAMERA
        word.startsWith("mic") -> AppPermission.MICROPHONE
        word == "location" || word == "gps" -> AppPermission.LOCATION
        word.startsWith("contact") -> AppPermission.CONTACTS
        word == "phone" || word == "call" -> AppPermission.PHONE
        word == "sms" || word.startsWith("text") || word.startsWith("message") -> AppPermission.SMS
        word == "calendar" -> AppPermission.CALENDAR
        word.startsWith("notification") -> AppPermission.NOTIFICATIONS
        else -> AppPermission.PHOTOS
    }

    private fun deviceControls(raw: String): Command? {
        val t = Numbers.digitize(raw)
        val short = t.split(" ").size <= 7
        fun has(words: String) = Regex("\\b($words)\\b").containsMatchIn(t)
        fun isAll(pattern: String) = Regex(pattern).matches(t)
        val off = has("off|disable|stop|kill")
        // "How do I find the volume of a cube" is a question, not an order.
        if (Regex("^(what|what's|why|how|who|when|where|which|does|did|explain|tell me|is|are)\\b").containsMatchIn(t)) return null

        if (isAll("(turn |switch |put )?(on |off |enable |disable )?(the |my )?(flashlight|torch|flash)( on| off)?")) return Command.Flashlight(!off)
        if (isAll("(turn|switch) (on|off) (the )?lights?")) return Command.Flashlight(!off)

        if (has("do not disturb|don't disturb")) return Command.DoNotDisturb(!off)
        if (isAll("(turn off|disable|stop|end|leave) (the )?(silent|vibrate)( mode)?") ||
            isAll("(ring|ringer|normal|sound|loud) mode") ||
            isAll("(turn|switch|put) (on )?(the |my )?(ringer|ring)( on| mode)?") ||
            isAll("(put |turn |set )?(my |the )?phone (on|to) (loud|normal|ring|ringer).*") ||
            t.startsWith("unsilence")
        ) return Command.SetRinger(Ringer.NORMAL)
        if (short && has("vibrate|vibration")) return Command.SetRinger(Ringer.VIBRATE)
        if (short && (has("silent") || isAll("silence( my| the)?( phone| ringer)?"))) return Command.SetRinger(Ringer.SILENT)

        val number = Regex("\\b(\\d{1,3})\\b").find(t)?.value?.toInt()?.coerceIn(0, 100)
        val up = has("up|raise|increase|higher|more|louder|brighter|brighten|boost")
        val down = has("down|lower|decrease|reduce|less|quieter|softer|dim|dimmer|darker")
        val top = has("max|maximum|full|highest|all the way up")
        val bottom = has("min|minimum|lowest")

        if (isAll("mute( (it|the (sound|volume|phone|music)|my phone|volume|sound))?")) return Command.VolumeSet(0)
        if (t.startsWith("unmute")) return Command.VolumeSet(50)
        if (has("volume") || isAll("(make it |turn it |a bit |be )?(louder|quieter|softer)") || isAll("(speak|talk) (up|louder|quieter)")) return when {
            number != null -> Command.VolumeSet(number)
            top -> Command.VolumeSet(100)
            bottom -> Command.VolumeSet(10)
            has("half") -> Command.VolumeSet(50)
            up -> Command.VolumeStep(true)
            down -> Command.VolumeStep(false)
            off -> Command.VolumeSet(0)
            else -> null
        }
        if (has("brightness") || isAll("(make (it|the screen) )?(brighter|dimmer|darker)") || isAll("(dim|brighten)( the| my)? screen")) return when {
            number != null -> Command.BrightnessSet(number)
            top -> Command.BrightnessSet(100)
            bottom -> Command.BrightnessSet(5)
            has("half") -> Command.BrightnessSet(50)
            up -> Command.BrightnessStep(true)
            down -> Command.BrightnessStep(false)
            else -> null
        }

        val tune = "(?:the |some |my |this |that )?(?:music|song|songs|track|video|playback|audio|podcast|one)"
        return when {
            isAll("(pause|stop)( $tune)?( playing)?") -> Command.MediaControl(Media.PAUSE)
            isAll("(play|resume|unpause|continue)( $tune)?( playing)?") -> Command.MediaControl(Media.PLAY)
            isAll("(play )?(the )?next( $tune)?") || isAll("skip( $tune| ahead)?") -> Command.MediaControl(Media.NEXT)
            isAll("(play )?(the )?(previous|last) $tune") || t == "previous" -> Command.MediaControl(Media.PREVIOUS)
            short && has("auto ?rotate|screen rotation|rotation") -> Command.AutoRotate(!off && !has("lock"))
            else -> null
        }
    }

    private fun toggles(t: String): Command? {
        val before = Regex("^(turn on|turn off|switch on|switch off|enable|disable|activate|deactivate) (?:the |my )?(.+)$").find(t)
        val after = Regex("^(?:turn |switch |put )?(?:the |my )?(.+) (on|off)$").find(t)
        val state = before?.groupValues?.get(1) ?: after?.groupValues?.get(2) ?: return null
        val name = before?.groupValues?.get(2) ?: after!!.groupValues[1]
        val toggle = when (name.removeSuffix(" mode").trim()) {
            "wifi", "wireless", "internet" -> Toggle.WIFI
            "bluetooth" -> Toggle.BLUETOOTH
            "mobile data", "cellular data", "data", "cellular", "mobile network" -> Toggle.MOBILE_DATA
            "airplane", "aeroplane", "flight", "plane" -> Toggle.AIRPLANE
            "hotspot", "hot spot", "mobile hotspot", "tethering", "personal hotspot" -> Toggle.HOTSPOT
            "location", "gps", "location services" -> Toggle.LOCATION
            "nfc", "n f c" -> Toggle.NFC
            "battery saver", "power saver", "power saving", "battery saving", "low power" -> Toggle.BATTERY_SAVER
            "dark", "dark theme", "night" -> Toggle.DARK_MODE
            else -> return null
        }
        return Command.Switch(toggle, on = !(state.endsWith("off") || state == "disable" || state == "deactivate"))
    }

    private fun notifications(t: String): Command? = when {
        !Regex("\\bnotifications?\\b|\\bmessages\\b").containsMatchIn(t) -> null
        t.matches(Regex("(clear|dismiss|delete|remove|close|get rid of)( all)?( of)?( my| the)? notifications?")) -> Command.ClearNotifications
        t.matches(Regex("(open|show|pull down|swipe down)( me)?( my| the)? notifications?( panel| shade| bar)?")) -> Command.Move(ScreenMove.NOTIFICATIONS)
        t.matches(Regex("(read|check|what are|tell me|do i have|any|are there|what's in)\\b.*(notifications?|messages)( to me| out| out loud)?")) -> Command.ReadNotifications
        else -> null
    }

    private fun screen(t: String): Command? {
        fun isAll(pattern: String) = Regex(pattern).matches(t)
        val move = when {
            isAll("(go |take me |move )?back( one)?( page| screen)?|previous (screen|page)") -> ScreenMove.BACK
            isAll("(go |take me |go to |go to the |open the )?home( screen)?|close( the| this)? app|exit( the| this)?( app)?|minimi[sz]e.*") -> ScreenMove.HOME
            isAll("(show |open |see )?(me )?(my |the )?(recent|recents|recent apps|open apps|running apps|app switcher)|switch apps?") -> ScreenMove.RECENTS
            isAll("(lock|turn off)( my| the)? (phone|screen|device)|lock( it)?|screen off") -> ScreenMove.LOCK
            isAll("(take |capture |grab )?(a |the )?(screenshot|screen capture)|capture( the| my)? screen") -> ScreenMove.SCREENSHOT
            isAll("(open |show )?(the )?quick settings( panel)?|(open |show )?(the )?control (center|centre|panel)") -> ScreenMove.QUICK_SETTINGS
            isAll("(scroll|swipe|page)( the (page|screen))?( down| up)?( a bit| more| again)?|(move )?(down|up)") ->
                if (Regex("\\bup\\b").containsMatchIn(t)) ScreenMove.SCROLL_UP else ScreenMove.SCROLL_DOWN
            isAll("swipe( to the)? left|next page") -> ScreenMove.SWIPE_LEFT
            isAll("swipe( to the)? right") -> ScreenMove.SWIPE_RIGHT
            else -> null
        }
        if (move != null) return Command.Move(move)
        if (isAll("read( me)?( out)?( the| my| this)? (screen|page)( to me| out loud| aloud| out)?|read (this|it)( to me| out loud| aloud| out)?|what's on (my|the|this) (screen|page)|what does (this|it|the screen) say")) return Command.ReadScreen
        Regex("^(?:tap|click|press|select|touch|hit|choose|tab)(?: on)?(?: the)? (.+?)(?: button| icon)?$").find(t)?.let { return Command.Tap(it.groupValues[1]) }
        // "write a poem about the sea" is for Claude.
        if (Regex("^write (me |us )?(an?|some|the)\\b").containsMatchIn(t) || t.startsWith("write me ")) return null
        Regex("^(?:type|enter|input|dictate|write)(?: in| out)? (.+)$").find(t)?.let { return Command.TypeText(it.groupValues[1]) }
        return null
    }

    private fun webAndMaps(t: String): Command? {
        if (t.matches(Regex("(navigate|directions|take me|drive me|get directions) home"))) return Command.Navigate("home")
        Regex(
            "^(?:navigate|directions|get directions|give me directions|show me directions|drive me|take me|show me the way|" +
                "find the way|how do i get|route) to (.+)$"
        ).find(t)?.let { return Command.Navigate(it.groupValues[1]) }
        Regex("^(?:where is|where's|find|locate) (?:the )?((?:nearest|closest) .+|.+ (?:near me|nearby))$").find(t)?.let { return Command.Navigate(it.groupValues[1]) }
        Regex("^(?:search|google|look up|browse)(?: the (?:web|internet)| online| google)?(?: for)? (.+?)(?: on google| online| on the (?:web|internet))?$").find(t)
            ?.let { return Command.WebSearch(it.groupValues[1]) }
        return null
    }

    private fun facts(t: String): Command? = when {
        t.matches(Regex("(what's |tell me |do you have |give me )?(the )?(current )?time( is it)?( right)?|what time is it|what's the time")) -> Command.TellTime
        t.matches(Regex("(what's|tell me|what)?( the| today's)? ?(date|day)( is it| is today| today)?( today)?|what's today|what day of the week is it")) -> Command.TellDate
        t.matches(Regex("(how much|what's|check|tell me|show me|do i have|is|how's)?( the| my| enough)? ?(phone )?battery( level| percentage| status| life| charge| percent)?( do i have| have i got| is| am i)?( left| remaining| at| now| low| okay| charging)*")) -> Command.TellBattery
        t.matches(Regex("(how much|do i have( any| enough)?|check( my| the)?|what's( my| the)?)( free)? ?(phone )?(storage|space|storage space)( do i have| is| have i got)?( left| free| available| remaining)?( on (my|this) phone)?")) -> Command.TellStorage
        t.matches(Regex("(am i|are we|is (my|the|this) phone) (online|offline|connected( to (the )?(internet|wifi))?|on (wifi|mobile data))|do i have (an? )?(internet|signal|connection|wifi)( connection)?|(is (the )?)?(wifi|internet) (connected|working)|check my (internet|connection|wifi)")) -> Command.TellConnection
        t.matches(Regex("(flip|toss) (a )?coin|heads or tails")) -> Command.FlipCoin
        t.matches(Regex("roll (a |the )?(die|dice)")) -> Command.RollDice(6)
        Regex("^roll (?:a |an )?(\\d+) sided (?:die|dice)$").find(Numbers.digitize(t)) != null ->
            Command.RollDice(Regex("\\d+").find(Numbers.digitize(t))!!.value.toInt().coerceIn(2, 1000))
        t.matches(Regex("(what's|tell me|find|give me) (?!(the|a|your) (phone |mobile )?number$)(.+)('s)? (phone |mobile |cell )?number")) && Regex("'s (phone |mobile |cell )?number$").containsMatchIn(t) ->
            Command.TellNumber(Regex("^(?:what's|tell me|find|give me) (?:my )?(.+)'s (?:phone |mobile |cell )?number$").find(t)!!.groupValues[1])
        Regex("^(?:what's|tell me|find|give me) the (?:phone |mobile |cell )?number (?:for|of) (.+)$").find(t) != null ->
            Command.TellNumber(Regex("number (?:for|of) (?:my )?(.+)$").find(t)!!.groupValues[1])
        t.matches(Regex("how much (charge|power)( do i have| is)?( left)?")) -> Command.TellBattery
        else -> null
    }

    private fun calculate(raw: String): Command? {
        val t = Numbers.digitize(raw).replace(Regex("^(what's|calculate|how much is|work out|compute) "), "")
        val n = "(-?\\d+(?:\\.\\d+)?)"
        Regex("^$n percent (of|off) $n$").find(t)?.let {
            val part = it.groupValues[1].toDouble() / 100 * it.groupValues[3].toDouble()
            return Command.Calculate(t, if (it.groupValues[2] == "off") it.groupValues[3].toDouble() - part else part)
        }
        Regex("^(?:the )?square root of $n$").find(t)?.let { return Command.Calculate(t, sqrt(it.groupValues[1].toDouble())) }
        Regex("^$n squared$").find(t)?.let { m -> return Command.Calculate(t, m.groupValues[1].toDouble().let { it * it }) }

        val op = "(plus|\\+|and|add|minus|take away|times|multiplied by|x|divided by|over)"
        if (!Regex("^$n(?: $op $n)+$").matches(t)) return null
        // Multiplication and division first, then addition and subtraction.
        val terms = mutableListOf(Regex("^$n").find(t)!!.value.toDouble())
        for (m in Regex(" $op $n").findAll(t)) {
            val x = m.groupValues[2].toDouble()
            when (m.groupValues[1]) {
                "times", "multiplied by", "x" -> terms[terms.lastIndex] *= x
                "divided by", "over" -> if (x == 0.0) return Command.Calculate(t, null) else terms[terms.lastIndex] /= x
                "minus", "take away" -> terms += -x
                else -> terms += x
            }
        }
        return Command.Calculate(t, terms.sum())
    }

    private fun openThings(t: String): Command? {
        Regex("^(?:uninstall|(?:delete|remove)(?=.+ app$)) (?:the |my )?(.+?)(?: app)?$").find(t)?.let { return Command.Uninstall(it.groupValues[1]) }
        if (t.matches(Regex("(record|take|shoot|film|capture|start recording)( a| me a| me)? (video|movie|clip)|(open )?(the )?video camera"))) return Command.OpenCamera(false, video = true)
        site(t)?.let { return Command.OpenSite(it) }
        if (t.matches(Regex("(take|snap|shoot|capture)( a| me a| me)? (photo|picture|pic)|(open |launch |start )?(the |my )?camera"))) return Command.OpenCamera(false)
        if (t.matches(Regex("(take|snap)( a| me a)? selfie|(open )?(the )?(front|selfie) camera"))) return Command.OpenCamera(true)
        val name = Regex("^(?:open up|open|launch|start|run|go to|show me|show|bring up|switch to|load)(?: the| my)? (.+?)(?: app| application)?$").find(t)?.groupValues?.get(1)
        val page = (name ?: t).let { if (Regex("\\bsettings?$").containsMatchIn(it)) settingsPage(it) else null }
        if (page != null) return Command.OpenSettings(page)
        return name?.let { Command.OpenApp(it) }
    }

    /** "go to wikipedia dot org". The speech model drops the dot now and then, so the common endings work without it. */
    private fun site(t: String): String? {
        val m = Regex("^(?:open|go to|visit|load|show me|bring up)(?: up)?(?: the)?(?: website| site| page)? (?:www dot )?([\\p{L}\\p{N} ]+?)(?: dot ([a-z]{2,6})(?: dot ([a-z]{2}))?| (com|org|net))$").find(t) ?: return null
        val end = listOf(m.groupValues[2], m.groupValues[3], m.groupValues[4]).filter { it.isNotEmpty() }
        return (listOf(m.groupValues[1].replace(" dot ", ".").replace(" ", "")) + end).joinToString(".")
    }

    private fun settingsPage(name: String): SettingsPage? = when (name.replace(Regex(" ?settings?$"), "").trim()) {
        "", "phone", "system", "android", "device" -> SettingsPage.MAIN
        "wifi" -> SettingsPage.WIFI
        "bluetooth" -> SettingsPage.BLUETOOTH
        "display", "screen", "brightness" -> SettingsPage.DISPLAY
        "sound", "volume", "audio", "sounds" -> SettingsPage.SOUND
        "battery", "power" -> SettingsPage.BATTERY
        "storage", "memory" -> SettingsPage.STORAGE
        "app", "apps", "application", "applications" -> SettingsPage.APPS
        "location" -> SettingsPage.LOCATION
        "security", "privacy" -> SettingsPage.SECURITY
        "accessibility" -> SettingsPage.ACCESSIBILITY
        "date", "time", "date and time" -> SettingsPage.DATE
        "language", "keyboard" -> SettingsPage.LANGUAGE
        "network", "internet", "mobile", "connection" -> SettingsPage.NETWORK
        else -> null
    }

    companion object {
        private val leadIn = Regex(
            "^(please|kindly|okay|ok|um|uh|hey|so|well|now|can you|could you|would you|will you|can i|i want you to|i want to|i'd like to|" +
                "i would like to|i need you to|i need to|let's|go ahead and|just|quickly|help me to|help me) (?=\\S)"
        )
        private val leadOut = Regex("(?<=\\S) (please|for me|right now|now|thanks|thank you|will you|would you)$")

        /** The speech model writes "7:30am", "7.30 a.m." and even "seven.30", which all mean the same. */
        private val writtenTimes = listOf(
            Regex("\\b([ap])\\.? ?m\\b\\.?") to "$1m",
            Regex("(?<=\\d)(?=[ap]m\\b)") to " ",
            Regex("\\b(\\d{1,2})[.:](\\d\\d)(?= [ap]m\\b)") to "$1 $2",
            Regex("\\b([a-z]+)[.:](\\d\\d)\\b") to "$1 $2",
        )

        /** Sentences the model really does mishear, taken from recordings. Each needs enough context to be safe. */
        private val soundAlikes = listOf(
            // It likes to put commands in the past tense: "turned on the flashlight".
            Regex("(?<=^|and |then )turned (?=(on|off|up|down|the|my|it)\\b)") to "turn ",
            Regex("(?<=^|and |then )(opened|open and|opening) (?=\\S)") to "open ",
            Regex("(?<=^|and |then )(called|calling) (?=\\S)") to "call ",
            Regex("(?<=^|and |then )(played) (?=\\S)") to "play ",
            Regex("^(scrolled|growled|grow|crawl|scowl|scroll it|school) (?=(up|down)$)") to "scroll ",
            Regex("(?<=\\bto )(by|bye) (?=\\S)") to "buy ",
            Regex("^setting (?=((an?|the) )?(alarm|larm|timer|reminder|volume|brightness)\\b)") to "set ",
            Regex("^could (?=(read|open|set|turn|play|call|text|remind|check|show) )") to "", // "Claude, read..."
            Regex("^(read|check) (my|me|the) (own(er)? \\w+|(in)?vitations?|vacations?)$") to "read my notifications",
            Regex("^(was|what) the (weather|whether|rather)\\b") to "what's the weather",
            Regex("(?<=\\b(volume|brightness) to )(this|the) (?=\\S)") to "",
            Regex("^(reminded|reminds|reminding) (?=me\\b)") to "remind ",
            Regex("^(said|sent|that|sat|set) (in )?(a|an|the) (?=(larm|lamb|lam)\\b)") to "set an ",
            Regex("\\b(larm|a larm|alarms) (?=for\\b)") to "alarm ",
            Regex("(?<=^(stop|stopped) )([ck]h?r[a-z]{1,2}mm?e?|crowd)(?= from\\b)") to "chrome",
            Regex("^(the )?(work|one|what) times?,? (is it|visit|missed)$") to "what time is it",
            Regex("^(said|sent|that|sat) (?=(the |my )?(volume|brightness|sound)\\b)") to "set ",
            Regex("^(said|sent|that|sat|set|at) (in )?(a|an|and|the) (?=(alarm|timer|reminder)\\b)") to "set an ",
            Regex("(?<=\\b(volume|brightness)) (two|too) (?=(\\d|ten|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|a hundred|one hundred|max|full|half))") to " to ",
            Regex("^(stuff|stopped) (?=.+ from (using|accessing|seeing|reading)\\b)") to "stop ",
            Regex("^(turn|switch) (on|off) (why|wife|y)( i| fi| fight| fire| five| find)?$") to "$1 $2 wifi",
            Regex("^(tax|texts|taxed|tex|next|vertex|tick|ticks) (?=.+ (saying|that says)\\b)") to "text ",
            Regex("^(?!(?:text|send|tell|message|sms|write|shoot|note|take|make|remember|remind|type|search|google|email|whatsapp)\\b)((?:\\w+ ){0,1}\\w+) saying (?=\\S)") to "text $1 saying ",
            Regex(" (an|and) (opened|an open) (?=\\S)") to " and open ",
            Regex("(?<=(flashlight|torch|bluetooth|wifi|music)) an (?=(open|turn|call|play)\\b)") to " and ",
            Regex("^(remind me (?!.* in ).+) and (?=((an?|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|fifty|\\d+) ){1,2}(minutes?|hours?)$)") to "$1 in ",
            Regex("^((?:open|launch|start|and|on|been) )(tick tock|tic tac|tick talk|take joke|take talk|take talks|tic toc)$") to "open tiktok",
            Regex("^((?:open|launch|start|and|on|been) )(what's up|what's app|what zap|was zap|web zap|what stop|whatsapp)$") to "open whatsapp",
        )
        private val spellings = listOf(
            Regex(" (wi fi|why fi|why five|wife i|wi-fi) ") to " wifi ",
            Regex(" blue tooth ") to " bluetooth ",
            Regex(" (flash light|flashlights) ") to " flashlight ",
            Regex(" (whats app|what's app|what sap) ") to " whatsapp ",
            Regex(" you tube ") to " youtube ",
            Regex(" face book ") to " facebook ",
            Regex(" (insta gram|in stagram) ") to " instagram ",
            Regex(" (g mail|gee mail) ") to " gmail ",
            Regex(" (a\\.?m\\.?|a m) ") to " am ",
            Regex(" (p\\.m\\.?|p m) ") to " pm ",
            Regex(" (per cent|%) ") to " percent ",
            Regex(" (air plane|aero plane) ") to " airplane ",
            Regex(" (e mail|e-mail) ") to " email ",
            Regex(" screen shot ") to " screenshot ",
            Regex(" un mute ") to " unmute ",
            Regex(" (what is|whats) ") to " what's ",
        )
    }
}

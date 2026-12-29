package com.personal.nova

import com.personal.nova.nlu.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class CommandParserTest {
    private val now = LocalDateTime.of(2026, 3, 10, 14, 0) // a Tuesday, 2 PM
    private val parser = CommandParser { now }
    private fun check(vararg cases: Pair<String, Command>) {
        val wrong = cases.mapNotNull { (said, want) -> parser.parse(said).takeIf { it != want }?.let { "\"$said\"\n   want $want\n   got  $it" } }
        assertEquals("${wrong.size} misunderstood:\n" + wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test fun calls() = check(
        "call mom" to Command.Call("mom"),
        "please call my mom" to Command.Call("mom"),
        "can you phone john smith on speaker" to Command.Call("john smith", true),
        "give sarah a call" to Command.Call("sarah"),
        "call sam on his mobile" to Command.Call("sam"),
        "make a phone call" to Command.Call(null),
        "make a call to david please" to Command.Call("david"),
        "dial oh one two three" to Command.Call("oh one two three"),
        "answer the phone" to Command.AnswerCall,
        "hang up" to Command.EndCall,
        "end the call" to Command.EndCall,
    )

    @Test fun messages() = check(
        "text sam saying i'm running late and i'm sorry" to Command.Text("sam", "i'm running late and i'm sorry"),
        "send a message to my mom that says happy birthday" to Command.Text("mom", "happy birthday"),
        "send a text to john" to Command.Text("john", null),
        "send john a text saying hello" to Command.Text("john", "hello"),
        "text sam i'm on my way" to Command.Text("sam i'm on my way", null),
        "tell sarah that dinner is ready" to Command.Text("sarah", "dinner is ready"),
        "send a message" to Command.Text(null, null),
    )

    @Test fun apps() = check(
        "open whats app" to Command.OpenApp("whatsapp"),
        "open you tube please" to Command.OpenApp("youtube"),
        "launch the calculator app" to Command.OpenApp("calculator"),
        "open the camera" to Command.OpenCamera(false),
        "take a selfie" to Command.OpenCamera(true),
        "open wi fi settings" to Command.OpenSettings(SettingsPage.WIFI),
        "open settings" to Command.OpenSettings(SettingsPage.MAIN),
        "navigate to the airport" to Command.Navigate("the airport"),
        "find the nearest petrol station" to Command.Navigate("nearest petrol station"),
        "search for chocolate cake recipes" to Command.WebSearch("chocolate cake recipes"),
        "google how tall is everest" to Command.WebSearch("how tall is everest"),
    )

    @Test fun alarmsAndTimers() = check(
        "set an alarm for seven thirty a m" to Command.SetAlarm(7, 30),
        "set an alarm for six p m" to Command.SetAlarm(18, 0),
        "set an alarm for seven" to Command.SetAlarm(19, 0), // next 7 o'clock after 2 PM
        "wake me up at six forty five" to Command.SetAlarm(6, 45),
        "wake me up at half past six" to Command.SetAlarm(6, 30),
        "set an alarm for quarter to eight in the evening" to Command.SetAlarm(19, 45),
        "set an alarm for seven oh five a m" to Command.SetAlarm(7, 5),
        "set an alarm for noon" to Command.SetAlarm(12, 0),
        "set an alarm in half an hour" to Command.SetAlarm(14, 30),
        "set an alarm" to Command.SetAlarm(null),
        "set a timer for ten minutes" to Command.SetTimer(600),
        "set a twenty five minute timer" to Command.SetTimer(1500),
        "start a timer for an hour and a half" to Command.SetTimer(5400),
        "set a timer for one minute and thirty seconds" to Command.SetTimer(90),
        "set a timer" to Command.SetTimer(null),
        "cancel the timer" to Command.CancelTimers,
        "cancel my alarm" to Command.ShowAlarms,
    )

    @Test fun remindersAndNotes() = check(
        "remind me to call the bank in twenty minutes" to Command.Remind("call the bank", now.plusMinutes(20)),
        "remind me at six p m to buy milk" to Command.Remind("buy milk", now.withHour(18)),
        "remind me tomorrow at nine to pay rent" to Command.Remind("pay rent", now.plusDays(1).withHour(9)),
        "remind me to water the plants tomorrow" to Command.Remind("water the plants", now.plusDays(1).withHour(9)),
        "remind me to look at the report" to Command.Remind("look at the report", null),
        "take a note" to Command.TakeNote(null),
        "make a note that the door code is four two" to Command.TakeNote("the door code is four two"),
        "remember to buy bread and milk" to Command.TakeNote("buy bread and milk"),
        "read my notes" to Command.ReadNotes,
        "delete all my notes" to Command.DeleteNotes,
    )

    @Test fun phoneControls() = check(
        "turn on the flash light" to Command.Flashlight(true),
        "torch off" to Command.Flashlight(false),
        "switch off the flashlight" to Command.Flashlight(false),
        "turn the volume up" to Command.VolumeStep(true),
        "set the volume to fifty percent" to Command.VolumeSet(50),
        "volume to maximum" to Command.VolumeSet(100),
        "make it quieter" to Command.VolumeStep(false),
        "mute" to Command.VolumeSet(0),
        "put my phone on silent" to Command.SetRinger(Ringer.SILENT),
        "turn off silent mode" to Command.SetRinger(Ringer.NORMAL),
        "put the phone on vibrate" to Command.SetRinger(Ringer.VIBRATE),
        "turn on do not disturb" to Command.DoNotDisturb(true),
        "set brightness to seventy" to Command.BrightnessSet(70),
        "dim the screen" to Command.BrightnessStep(false),
        "pause the music" to Command.MediaControl(Media.PAUSE),
        "play some music" to Command.MediaControl(Media.PLAY),
        "next song" to Command.MediaControl(Media.NEXT),
        "previous track" to Command.MediaControl(Media.PREVIOUS),
        "turn off wi fi" to Command.Switch(Toggle.WIFI, false),
        "turn bluetooth on" to Command.Switch(Toggle.BLUETOOTH, true),
        "enable airplane mode" to Command.Switch(Toggle.AIRPLANE, true),
        "turn on battery saver" to Command.Switch(Toggle.BATTERY_SAVER, true),
    )

    @Test fun screenControl() = check(
        "go back" to Command.Move(ScreenMove.BACK),
        "go to the home screen" to Command.Move(ScreenMove.HOME),
        "lock my phone" to Command.Move(ScreenMove.LOCK),
        "take a screen shot" to Command.Move(ScreenMove.SCREENSHOT),
        "scroll down" to Command.Move(ScreenMove.SCROLL_DOWN),
        "scroll up a bit" to Command.Move(ScreenMove.SCROLL_UP),
        "show my notifications" to Command.Move(ScreenMove.NOTIFICATIONS),
        "tap on the send button" to Command.Tap("send"),
        "type hello and welcome" to Command.TypeText("hello and welcome"),
        "read my notifications" to Command.ReadNotifications,
        "do i have any new messages" to Command.ReadNotifications,
        "clear all notifications" to Command.ClearNotifications,
    )

    @Test fun appPermissions() = check(
        "which apps can use my microphone" to Command.WhoCanUse(AppPermission.MICROPHONE),
        "what apps have access to my location" to Command.WhoCanUse(AppPermission.LOCATION),
        "what permissions does instagram have" to Command.ListPermissions("instagram"),
        "open permissions for whats app" to Command.ShowPermissions("whatsapp"),
        "show youtube's permissions" to Command.ShowPermissions("youtube"),
        "open the permission manager" to Command.ShowPermissions(null),
        "stop instagram from using my camera" to Command.ChangePermission("instagram", AppPermission.CAMERA, false),
        "revoke location access for facebook" to Command.ChangePermission("facebook", AppPermission.LOCATION, false),
        "let maps use my location" to Command.ChangePermission("maps", AppPermission.LOCATION, true),
        "give zoom microphone permission" to Command.ChangePermission("zoom", AppPermission.MICROPHONE, true),
    )

    @Test fun questions() = check(
        "what time is it" to Command.TellTime,
        "what's the time" to Command.TellTime,
        "what is the date today" to Command.TellDate,
        "what day is it" to Command.TellDate,
        "how much battery do i have left" to Command.TellBattery,
        "what is twelve times seven" to Command.Calculate("12 times 7", 84.0),
        "what is twenty percent of eighty" to Command.Calculate("20 percent of 80", 16.0),
        "two plus three times four" to Command.Calculate("2 plus 3 times 4", 14.0),
        "never mind" to Command.Cancel,
        "stop listening" to Command.StopListening,
        "what can you do" to Command.Help,
        "purple elephants dance" to Command.Unknown("purple elephants dance"),
    )

    /** Claude is told to use exactly these sentences, and the app shows them to the user. */
    @Test fun everyExampleWorks() {
        val lost = Examples.groups.flatMap { it.second }.filter { said -> parser.parseAll(said).any { it is Command.Unknown } }
        assertEquals(emptyList<String>(), lost)
    }

    @Test fun messagingApps() = check(
        "send a whatsapp to sam saying i'm on my way" to Command.Text("sam", "i'm on my way", true),
        "whatsapp mom i'm late" to Command.Text("mom i'm late", null, true),
        "send a message to sam on whatsapp saying hello and goodbye" to Command.Text("sam", "hello and goodbye", true),
        "open whatsapp" to Command.OpenApp("whatsapp"),
        "email sam saying the report is ready" to Command.Email("sam", "the report is ready"),
        "send an e mail to katherine" to Command.Email("katherine", null),
        "open my email" to Command.OpenApp("email"),
    )

    @Test fun searchPlayAndSites() = check(
        "search youtube for guitar lessons" to Command.SearchIn(SearchPlace.YOUTUBE, "guitar lessons"),
        "search for headphones on amazon" to Command.SearchIn(SearchPlace.AMAZON, "headphones"),
        "find pizza on google maps" to Command.SearchIn(SearchPlace.MAPS, "pizza"),
        "play despacito" to Command.Play("despacito", null),
        "play adele on spotify" to Command.Play("adele", "spotify"),
        "play funny cats on youtube" to Command.SearchIn(SearchPlace.YOUTUBE, "funny cats"),
        "watch cooking videos" to Command.SearchIn(SearchPlace.YOUTUBE, "cooking videos"),
        "play the next song" to Command.MediaControl(Media.NEXT),
        "play music" to Command.MediaControl(Media.PLAY),
        "go to wikipedia dot org" to Command.OpenSite("wikipedia.org"),
        "open bbc dot co dot uk" to Command.OpenSite("bbc.co.uk"),
        "open amazon.com" to Command.OpenSite("amazon.com"),
        "uninstall facebook" to Command.Uninstall("facebook"),
        "delete the facebook app" to Command.Uninstall("facebook"),
        "record a video" to Command.OpenCamera(false, true),
    )

    @Test fun calendarAndRepeatingAlarms() {
        val weekdays = DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY
        check(
            "what's on my calendar" to Command.Agenda(LocalDate.of(2026, 3, 10)),
            "what's on my calendar tomorrow" to Command.Agenda(LocalDate.of(2026, 3, 11)),
            "what do i have on friday" to Command.Agenda(LocalDate.of(2026, 3, 13)),
            "do i have any meetings today" to Command.Agenda(LocalDate.of(2026, 3, 10)),
            "what do i have to do" to Command.ListReminders,
            "add dentist to my calendar on friday at three p m" to Command.AddEvent("dentist", LocalDateTime.of(2026, 3, 13, 15, 0)),
            "schedule a meeting with sam tomorrow at ten a m" to Command.AddEvent("meeting with sam", LocalDateTime.of(2026, 3, 11, 10, 0)),
            "add lunch with mom to my calendar" to Command.AddEvent("lunch with mom", null),
            "set an alarm for seven a m every weekday" to Command.SetAlarm(7, 0, weekdays),
            "wake me up at six thirty every monday and friday" to Command.SetAlarm(6, 30, setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)),
            "set a daily alarm for eight a m" to Command.SetAlarm(8, 0, DayOfWeek.entries.toSet()),
        )
    }

    @Test fun moreAnswers() = check(
        "how much storage do i have left" to Command.TellStorage,
        "am i online" to Command.TellConnection,
        "read the screen" to Command.ReadScreen,
        "what's sam's number" to Command.TellNumber("sam"),
        "what's the phone number for sam" to Command.TellNumber("sam"),
        "flip a coin" to Command.FlipCoin,
        "roll a twenty sided dice" to Command.RollDice(20),
        "is my battery low" to Command.TellBattery,
        "what's my battery level" to Command.TellBattery,
    )

    /** Real questions that share words with commands. They have to reach Claude. */
    @Test fun questionsAreNotCommands() {
        val questions = listOf(
            "how do i find the volume of a cube with sides of 10", "what is the battery life of an iphone", "tell me a joke", "tell us a story about a dragon",
            "write a poem about the sea", "what's the time in tokyo", "what's the weather tomorrow", "what does silent mode do", "why is the sky blue",
            "how many people live in france", "translate good morning into french", "who won the world cup in 2018", "let's play a game", "what's the tallest building in the world",
            "what day is christmas", "how much is 50 euros in dollars", "what's a good number of hours to sleep", "is it safe to eat raw salmon", "what's the capital of peru and how big is it",
        )
        assertEquals(emptyList<String>(), questions.filter { said -> parser.parseAll(said).singleOrNull() !is Command.Unknown }.map { "$it -> ${parser.parseAll(it)}" })
    }

    @Test fun severalAtOnce() {
        assertEquals(listOf(Command.Flashlight(true), Command.OpenCamera(false)), parser.parseAll("turn on the flashlight and open the camera"))
        assertEquals(
            listOf(Command.OpenApp("youtube"), Command.VolumeStep(true), Command.TellTime),
            parser.parseAll("open youtube then turn up the volume and tell me the time"),
        )
        assertEquals(listOf(Command.OpenApp("rock and roll radio")), parser.parseAll("open rock and roll radio"))
        assertEquals(listOf(Command.TakeNote("turn on the oven and open the window")), parser.parseAll("note that turn on the oven and open the window"))
    }

    /** Exact mistakes the speech model made on recordings. */
    @Test fun misheardWords() {
        check(
            "said the volume two fifty percent" to Command.VolumeSet(50),
            "that the volume two fifty percent" to Command.VolumeSet(50),
            "that and alarm for seven thirty am" to Command.SetAlarm(7, 30),
            "turn off why i" to Command.Switch(Toggle.WIFI, false),
            "turn off why fight" to Command.Switch(Toggle.WIFI, false),
            "stuff chrome from using my location" to Command.ChangePermission("chrome", AppPermission.LOCATION, false),
            "tax sam saying i am running late" to Command.Text("sam", "i am running late"),
            "sam saying i am running ten minutes late" to Command.Text("sam", "i am running ten minutes late"),
            "the sam saying i am running ten minutes late" to Command.Text("sam", "i am running ten minutes late"),
            "vertex sam saying hello" to Command.Text("sam", "hello"),
            "ticks sam saying i am running late" to Command.Text("sam", "i am running late"),
            "said in the alarm for seven thirty am" to Command.SetAlarm(7, 30),
            "remind me to buy milk and twenty minutes" to Command.Remind("buy milk", now.plusMinutes(20)),
            "open what's up" to Command.OpenApp("whatsapp"),
            "open tick tock" to Command.OpenApp("tiktok"),
            "open take joke" to Command.OpenApp("tiktok"),
        )
        val both = listOf(Command.Flashlight(true), Command.OpenCamera(false))
        assertEquals(both, parser.parseAll("turn on the flashlight and opened the camera"))
        assertEquals(both, parser.parseAll("turn on the flashlight an open the camera"))
    }

    /** The repairs above must leave correct sentences alone. */
    @Test fun repairsDoNoHarm() = check(
        "set the volume to twenty" to Command.VolumeSet(20),
        "take a note saying buy milk" to Command.TakeNote("buy milk"),
        "remind me to buy bread and milk in two hours" to Command.Remind("buy bread and milk", now.plusHours(2)),
        "remind me to call dad in one hour and twenty minutes" to Command.Remind("call dad", now.plusMinutes(80)),
        "text sam saying stop saying that" to Command.Text("sam", "stop saying that"),
        "next song" to Command.MediaControl(Media.NEXT),
    )

    @Test fun numbers() {
        assertEquals("125", Numbers.digitize("one hundred and twenty five"))
        assertEquals("2300", Numbers.digitize("two thousand three hundred"))
        assertEquals("3.5", Numbers.digitize("three point five"))
        assertEquals("0123345", Numbers.phoneNumber("oh one two double three four five"))
        assertEquals("911", Numbers.phoneNumber("nine one one"))
        assertEquals(null, Numbers.phoneNumber("one direction"))
    }

    /** What the speech model really wrote for recordings of these commands. */
    @Test fun understandsTheSpeechModelsHabits() {
        for ((heard, meant) in listOf(
            "Turned on the flashlight." to "turn on the flashlight", "turned off Wi-Fi" to "turn off wifi", "Turned on the flashlight and open the camera." to "turn on the flashlight and open the camera",
            "set in a larm for 7:30am." to "set an alarm for seven thirty am", "said in a larm for seven.30 a.m." to "set an alarm for seven thirty am",
            "setting alarm for seven:30am." to "set an alarm for seven thirty am", "Set an alarm for 7.30 p.m." to "set an alarm for seven thirty pm",
            "stopped crime from using my location." to "stop chrome from using my location", "Set the volume to 50%." to "set the volume to fifty percent",
            "Remind me to by milk in 20 minutes." to "remind me to buy milk in twenty minutes", "one time is it?" to "what time is it", "Call mom!" to "call mom",
            "read my owner vacations." to "read my notifications", "could read my owner vacations" to "read my notifications", "at a timer for ten minutes" to "set a timer for ten minutes", "set a volume to this fifty percent." to "set the volume to fifty percent",
        )) assertEquals(heard, parser.parseAll(meant), parser.parseAll(heard))
    }
}

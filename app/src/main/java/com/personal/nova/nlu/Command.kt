package com.personal.nova.nlu

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/** A group of abilities the user can switch on or off as a unit. */
enum class Power(val title: String, val detail: String) {
    CALLS("Calls", "Phone people, answer and hang up"),
    MESSAGES("Messages", "Send texts and WhatsApp messages, draft emails"),
    APPS("Apps and web", "Open, search and remove apps, play music, use the camera, maps and web"),
    TIME("Time and notes", "Alarms, timers, reminders, calendar and notes"),
    DEVICE("Phone controls", "Flashlight, volume, brightness, music, silent mode"),
    NOTIFICATIONS("Notifications", "Read out and clear your notifications"),
    SCREEN("Screen control", "Go back, scroll, tap, type and read the screen in other apps"),
    PERMISSIONS("App permissions", "Check and change what other apps may access"),
}

/** What a command may do while the phone is locked. */
enum class LockRule {
    /** Harmless, always allowed. */
    FREE,

    /** Private or costly. Allowed on the lock screen only if the user opted in. */
    PRIVATE,

    /** Needs the real screen, so it can never work while locked. */
    UNLOCKED,
}

enum class Toggle(val spoken: String) {
    WIFI("Wi-Fi"), BLUETOOTH("Bluetooth"), MOBILE_DATA("mobile data"), AIRPLANE("airplane mode"),
    HOTSPOT("hotspot"), LOCATION("location"), NFC("NFC"), BATTERY_SAVER("battery saver"),
    DARK_MODE("dark mode"),
}

enum class SettingsPage(val spoken: String) {
    MAIN("settings"), WIFI("Wi-Fi settings"), BLUETOOTH("Bluetooth settings"), DISPLAY("display settings"),
    SOUND("sound settings"), BATTERY("battery settings"), STORAGE("storage settings"), APPS("app settings"),
    LOCATION("location settings"), SECURITY("security settings"), ACCESSIBILITY("accessibility settings"),
    DATE("date settings"), LANGUAGE("language settings"), NETWORK("network settings"),
}

enum class AppPermission(val spoken: String) {
    CAMERA("camera"), MICROPHONE("microphone"), LOCATION("location"), CONTACTS("contacts"),
    PHONE("phone"), SMS("SMS"), CALENDAR("calendar"), PHOTOS("photos and videos"),
    NOTIFICATIONS("notifications"),
}

enum class Ringer { NORMAL, VIBRATE, SILENT }
enum class Media { PLAY, PAUSE, NEXT, PREVIOUS }
enum class ScreenMove {
    BACK, HOME, RECENTS, LOCK, SCREENSHOT, NOTIFICATIONS, QUICK_SETTINGS,
    SCROLL_DOWN, SCROLL_UP, SWIPE_LEFT, SWIPE_RIGHT,
}

/** Places that can be searched by name. The link opens in the app when it is installed, otherwise in the browser. */
enum class SearchPlace(val spoken: String, val names: List<String>, val link: String) {
    YOUTUBE("YouTube", listOf("youtube"), "https://www.youtube.com/results?search_query="),
    SPOTIFY("Spotify", listOf("spotify"), "https://open.spotify.com/search/"),
    PLAY_STORE("the Play Store", listOf("play store", "google play", "app store"), "https://play.google.com/store/search?c=apps&q="),
    MAPS("Maps", listOf("maps", "google maps", "the map"), "https://www.google.com/maps/search/?api=1&query="),
    AMAZON("Amazon", listOf("amazon"), "https://www.amazon.com/s?k="),
    EBAY("eBay", listOf("ebay", "e bay"), "https://www.ebay.com/sch/i.html?_nkw="),
    NETFLIX("Netflix", listOf("netflix"), "https://www.netflix.com/search?q="),
    TIKTOK("TikTok", listOf("tiktok", "tick tock", "tic toc"), "https://www.tiktok.com/search?q="),
    INSTAGRAM("Instagram", listOf("instagram"), "https://www.instagram.com/explore/search/keyword/?q="),
    FACEBOOK("Facebook", listOf("facebook"), "https://www.facebook.com/search/top?q="),
    X("X", listOf("twitter", "x"), "https://x.com/search?q="),
    REDDIT("Reddit", listOf("reddit", "read it"), "https://www.reddit.com/search/?q="),
    PINTEREST("Pinterest", listOf("pinterest"), "https://www.pinterest.com/search/pins/?q="),
    WIKIPEDIA("Wikipedia", listOf("wikipedia"), "https://en.wikipedia.org/w/index.php?search="),
}

sealed interface Command {
    val power: Power? get() = null
    val lock: LockRule get() = LockRule.FREE

    // Calls and messages
    data class Call(val target: String?, val speaker: Boolean = false) : Command {
        override val power get() = Power.CALLS
        override val lock get() = LockRule.PRIVATE
    }
    data class DialNumber(val number: String, val name: String, val speaker: Boolean) : Command {
        override val power get() = Power.CALLS
        override val lock get() = LockRule.PRIVATE
    }
    data object AnswerCall : Command { override val power get() = Power.CALLS }
    data object EndCall : Command { override val power get() = Power.CALLS }

    /** [body] is null when the words had no clear divider, so [target] may still contain the message. */
    data class Text(val target: String?, val body: String?, val whatsApp: Boolean = false) : Command {
        override val power get() = Power.MESSAGES
        override val lock get() = if (whatsApp) LockRule.UNLOCKED else LockRule.PRIVATE
    }
    data class SendSms(val number: String, val name: String, val body: String) : Command {
        override val power get() = Power.MESSAGES
        override val lock get() = LockRule.PRIVATE
    }

    data class SendWhatsApp(val number: String, val name: String, val body: String) : Command {
        override val power get() = Power.MESSAGES
        override val lock get() = LockRule.UNLOCKED
    }
    data class Email(val target: String?, val body: String?) : Command {
        override val power get() = Power.MESSAGES
        override val lock get() = LockRule.UNLOCKED
    }
    data class DraftEmail(val address: String, val name: String, val body: String) : Command {
        override val power get() = Power.MESSAGES
        override val lock get() = LockRule.UNLOCKED
    }
    data class TellNumber(val name: String) : Command {
        override val power get() = Power.CALLS
        override val lock get() = LockRule.PRIVATE
    }

    // Apps and web
    data class OpenApp(val name: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class LaunchPackage(val packageName: String, val label: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class OpenCamera(val selfie: Boolean, val video: Boolean = false) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class Navigate(val place: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class WebSearch(val query: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class SearchIn(val place: SearchPlace, val query: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class OpenSite(val host: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    /** [app] is the spoken name of a music app, then its package once it has been found. */
    data class Play(val query: String, val app: String?) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class Uninstall(val app: String) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }
    data class OpenSettings(val page: SettingsPage) : Command {
        override val power get() = Power.APPS
        override val lock get() = LockRule.UNLOCKED
    }

    // Time
    data class SetAlarm(val hour: Int?, val minute: Int = 0, val days: Set<DayOfWeek> = emptySet()) : Command { override val power get() = Power.TIME }
    data object ShowAlarms : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.UNLOCKED
    }
    data class SetTimer(val seconds: Int?) : Command { override val power get() = Power.TIME }
    data object CancelTimers : Command { override val power get() = Power.TIME }
    data class Remind(val what: String?, val at: LocalDateTime?) : Command { override val power get() = Power.TIME }
    data object ListReminders : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.PRIVATE
    }
    data object ClearReminders : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.PRIVATE
    }
    data class TakeNote(val text: String?) : Command { override val power get() = Power.TIME }
    data class Agenda(val day: LocalDate) : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.PRIVATE
    }
    data class AddEvent(val what: String?, val at: LocalDateTime?) : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.UNLOCKED
    }
    data object ReadNotes : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.PRIVATE
    }
    data object DeleteNotes : Command {
        override val power get() = Power.TIME
        override val lock get() = LockRule.PRIVATE
    }

    // Phone controls
    data class Flashlight(val on: Boolean) : Command { override val power get() = Power.DEVICE }
    data class VolumeStep(val up: Boolean) : Command { override val power get() = Power.DEVICE }
    data class VolumeSet(val percent: Int) : Command { override val power get() = Power.DEVICE }
    data class SetRinger(val mode: Ringer) : Command { override val power get() = Power.DEVICE }
    data class DoNotDisturb(val on: Boolean) : Command { override val power get() = Power.DEVICE }
    data class BrightnessStep(val up: Boolean) : Command { override val power get() = Power.DEVICE }
    data class BrightnessSet(val percent: Int) : Command { override val power get() = Power.DEVICE }
    data class MediaControl(val action: Media) : Command { override val power get() = Power.DEVICE }
    data class AutoRotate(val on: Boolean) : Command { override val power get() = Power.DEVICE }
    data class Switch(val toggle: Toggle, val on: Boolean) : Command {
        override val power get() = Power.DEVICE
        override val lock get() = LockRule.UNLOCKED
    }

    // Notifications
    data object ReadNotifications : Command {
        override val power get() = Power.NOTIFICATIONS
        override val lock get() = LockRule.PRIVATE
    }
    data object ClearNotifications : Command {
        override val power get() = Power.NOTIFICATIONS
        override val lock get() = LockRule.PRIVATE
    }

    // Screen control
    data class Move(val move: ScreenMove) : Command {
        override val power get() = Power.SCREEN
        override val lock get() = if (move == ScreenMove.LOCK) LockRule.FREE else LockRule.UNLOCKED
    }
    data class Tap(val label: String) : Command {
        override val power get() = Power.SCREEN
        override val lock get() = LockRule.UNLOCKED
    }
    data class TypeText(val text: String) : Command {
        override val power get() = Power.SCREEN
        override val lock get() = LockRule.UNLOCKED
    }

    data object ReadScreen : Command {
        override val power get() = Power.SCREEN
        override val lock get() = LockRule.UNLOCKED
    }

    // App permissions
    data class ShowPermissions(val app: String?) : Command {
        override val power get() = Power.PERMISSIONS
        override val lock get() = LockRule.UNLOCKED
    }
    data class ListPermissions(val app: String) : Command {
        override val power get() = Power.PERMISSIONS
        override val lock get() = LockRule.PRIVATE
    }
    data class WhoCanUse(val permission: AppPermission) : Command {
        override val power get() = Power.PERMISSIONS
        override val lock get() = LockRule.PRIVATE
    }
    data class ChangePermission(val app: String, val permission: AppPermission, val allow: Boolean) : Command {
        override val power get() = Power.PERMISSIONS
        override val lock get() = LockRule.UNLOCKED
    }

    // Answers that need nothing from the phone's private data
    data object TellTime : Command
    data object TellDate : Command
    data object TellBattery : Command
    data object TellStorage : Command
    data object TellConnection : Command
    data object FlipCoin : Command
    data class RollDice(val sides: Int) : Command
    data class Calculate(val spoken: String, val result: Double?) : Command

    // Talking to the assistant itself
    data object Help : Command
    data object Repeat : Command
    data object Cancel : Command
    data object StopListening : Command
    data class SmallTalk(val reply: String) : Command
    data class Unknown(val heard: String) : Command
}

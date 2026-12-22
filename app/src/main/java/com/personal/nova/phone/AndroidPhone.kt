package com.personal.nova.phone

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
import android.view.KeyEvent
import com.personal.nova.R
import com.personal.nova.core.Contact
import com.personal.nova.core.InstalledApp
import com.personal.nova.core.Phone
import com.personal.nova.core.Store
import com.personal.nova.nlu.AppPermission
import com.personal.nova.nlu.Command
import com.personal.nova.nlu.LockRule
import com.personal.nova.nlu.Media
import com.personal.nova.nlu.Ringer
import com.personal.nova.nlu.ScreenMove
import com.personal.nova.nlu.SearchPlace
import com.personal.nova.nlu.SettingsPage
import com.personal.nova.nlu.Times
import com.personal.nova.nlu.Toggle
import com.personal.nova.ui.MainActivity
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Carries out commands with Android's own features. Runs off the main thread and may block. */
class AndroidPhone(private val context: Context, private val store: Store) : Phone {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val packages = context.packageManager

    override val confirmsFirst get() = store.confirmsFirst

    override fun contacts(): List<Contact> {
        val columns = arrayOf(CommonDataKinds.Phone.DISPLAY_NAME, CommonDataKinds.Phone.NUMBER, CommonDataKinds.Phone.TYPE)
        val cursor = context.contentResolver.query(CommonDataKinds.Phone.CONTENT_URI, columns, null, null, null) ?: return emptyList()
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val name = it.getString(0) ?: continue
                    val number = it.getString(1) ?: continue
                    add(Contact(name, number, it.getInt(2) == CommonDataKinds.Phone.TYPE_MOBILE))
                }
            }
        }
    }

    override fun emails(): List<Contact> {
        val columns = arrayOf(CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, CommonDataKinds.Email.ADDRESS)
        val cursor = context.contentResolver.query(CommonDataKinds.Email.CONTENT_URI, columns, null, null, null) ?: return emptyList()
        return cursor.use { buildList { while (it.moveToNext()) add(Contact(it.getString(0) ?: continue, it.getString(1) ?: continue)) } }
    }

    override fun apps(): List<InstalledApp> =
        packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { InstalledApp(it.loadLabel(packages).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != context.packageName }.distinctBy { it.packageName }

    override fun blocker(command: Command): String? {
        val power = command.power ?: return null
        if (!store.isOn(power)) return "\"${power.title}\" is switched off in my settings."
        if (command.lock == LockRule.UNLOCKED && keyguard.isKeyguardLocked) return "Unlock your phone first, then ask me again."
        if (command.lock == LockRule.PRIVATE && keyguard.isDeviceLocked && !store.allowWhenLocked)
            return "Your phone is locked. Unlock it first, or allow this on the lock screen in my settings."
        Access.neededFor(command).firstOrNull { !it.granted(context) }?.let { return needs(it) }
        if (Access.SCREEN in Access.neededFor(command) && ScreenControl.instance == null) return "Screen control is still starting. Try again in a moment."
        val canOpen = MainActivity.visible || Access.ASSISTANT.granted(context) || Access.SCREEN.granted(context)
        if (Access.opensScreen(command) && !canOpen) return needs(Access.ASSISTANT)
        return null
    }

    private fun needs(access: Access): String {
        val open = PendingIntent.getActivity(
            context, access.ordinal, Intent(context, MainActivity::class.java).putExtra(MainActivity.TAB, MainActivity.ACCESS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        notifications.notify(
            2, Notification.Builder(context, "reminders").setSmallIcon(R.drawable.ic_nova)
                .setContentTitle("Nova needs: ${access.title}").setContentText("Tap to turn it on.").setContentIntent(open).setAutoCancel(true).build()
        )
        return "I need \"${access.title}\" turned on for that. Tap the notification I've just sent, and I'll show you where."
    }

    override fun perform(command: Command): String = try {
        act(command)
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed: ${command::class.simpleName}", e)
        "Android didn't allow that."
    } catch (e: Exception) {
        Log.w(TAG, "Failed: ${command::class.simpleName}", e)
        "Sorry, that didn't work."
    }

    private fun act(command: Command): String = when (command) {
        is Command.DialNumber -> dial(command)
        Command.AnswerCall -> answer()
        Command.EndCall -> @Suppress("DEPRECATION") if (telecom.endCall()) "Call ended." else "There's no call to end."
        is Command.SendSms -> sendSms(command)
        is Command.SendWhatsApp -> sendWhatsApp(command)
        is Command.DraftEmail -> {
            show(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(command.address)}?body=${Uri.encode(command.body)}")).putExtra(Intent.EXTRA_TEXT, command.body))
            "Your email to ${command.name} is ready. Check it, then press send."
        }

        is Command.LaunchPackage -> packages.getLaunchIntentForPackage(command.packageName)
            ?.let { show(it); "Opening ${command.label}." } ?: "I can't open ${command.label}."
        is Command.OpenCamera -> {
            show(Intent(if (command.video) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                if (command.selfie) putExtra("android.intent.extras.CAMERA_FACING", 1).putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            })
            if (command.video) "The video camera's open. Press record when you're ready." else "Camera's open."
        }
        is Command.Navigate -> navigate(command.place)
        is Command.WebSearch -> {
            show(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", command.query))
            "Searching the web for ${command.query}." + ifOffline()
        }
        is Command.SearchIn -> {
            show(Intent(Intent.ACTION_VIEW, Uri.parse(command.place.link + Uri.encode(command.query))))
            "Here's ${command.query} on ${command.place.spoken}." + ifOffline()
        }
        is Command.OpenSite -> { show(Intent(Intent.ACTION_VIEW, Uri.parse("https://${command.host}"))); "Opening ${command.host}." + ifOffline() }
        is Command.Play -> play(command)
        is Command.Uninstall -> {
            val name = label(command.app)
            @Suppress("DEPRECATION") show(Intent(Intent.ACTION_DELETE, Uri.parse("package:${command.app}")))
            "Android is asking whether to remove $name. Tap OK if you're sure."
        }
        is Command.OpenSettings -> { show(Intent(page(command.page))); "Opening ${command.page.spoken}." }

        is Command.SetAlarm -> {
            show(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, command.hour).putExtra(AlarmClock.EXTRA_MINUTES, command.minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true).apply {
                    // Android counts Sunday as 1.
                    if (command.days.isNotEmpty()) putExtra(AlarmClock.EXTRA_DAYS, ArrayList(command.days.map { it.value % 7 + 1 }))
                })
            "Alarm set for ${Times.spoken(command.hour ?: 0, command.minute)}${spokenDays(command.days)}."
        }
        Command.ShowAlarms -> { show(Intent(AlarmClock.ACTION_SHOW_ALARMS)); "Here are your alarms." }
        is Command.SetTimer -> {
            val seconds = command.seconds ?: 0
            Reminders.add(context, "Your timer for ${Times.spokenDuration(seconds)} is done", System.currentTimeMillis() + seconds * 1_000L, isTimer = true)
            "Timer set for ${Times.spokenDuration(seconds)}."
        }
        Command.CancelTimers -> {
            val ringing = notifications.activeNotifications.filter { it.notification.channelId == "timers" }
            ringing.forEach { notifications.cancel(it.id) }
            val running = Reminders.cancel(context, timers = true)
            if (ringing.isEmpty() && running == 0) "There's no timer running." else "Timer cancelled."
        }
        is Command.Remind -> {
            val at = command.at!!
            Reminders.add(context, command.what!!, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), isTimer = false)
            "Okay, I'll remind you ${spokenMoment(at)}: ${command.what}."
        }
        Command.ListReminders -> store.reminders.filter { !it.isTimer }.sortedBy { it.at }.let { list ->
            if (list.isEmpty()) "You have no reminders." else list.joinToString(". ", postfix = ".") {
                "${it.what}, ${spokenMoment(LocalDateTime.ofInstant(Instant.ofEpochMilli(it.at), ZoneId.systemDefault()))}"
            }
        }
        Command.ClearReminders -> if (Reminders.cancel(context, timers = false) == 0) "You have no reminders." else "Reminders deleted."
        is Command.Agenda -> agenda(command.day)
        is Command.AddEvent -> {
            val start = command.at!!.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            show(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, command.what!!.replaceFirstChar { it.uppercase() })
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 3_600_000))
            "${command.what.replaceFirstChar { it.uppercase() }}, ${spokenMoment(command.at)}. Check it, then press save."
        }
        is Command.TakeNote -> { store.notes += command.text!!.replaceFirstChar { it.uppercase() }; "Noted." }
        Command.ReadNotes -> store.notes.let { if (it.isEmpty()) "You have no notes." else it.takeLast(10).joinToString(". ", postfix = ".") }
        Command.DeleteNotes -> { store.notes = emptyList(); "Notes deleted." }

        is Command.Flashlight -> flashlight(command.on)
        is Command.VolumeStep -> {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            setVolume(audio.getStreamVolume(AudioManager.STREAM_MUSIC) + maxOf(1, max / 6) * if (command.up) 1 else -1)
        }
        is Command.VolumeSet -> setVolume(Math.round(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * command.percent / 100f))
        is Command.SetRinger -> {
            audio.ringerMode = when (command.mode) {
                Ringer.NORMAL -> AudioManager.RINGER_MODE_NORMAL
                Ringer.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
                Ringer.SILENT -> AudioManager.RINGER_MODE_SILENT
            }
            when (command.mode) { Ringer.NORMAL -> "Your ringer is on."; Ringer.VIBRATE -> "Set to vibrate."; Ringer.SILENT -> "Your phone is on silent." }
        }
        is Command.DoNotDisturb -> {
            notifications.setInterruptionFilter(if (command.on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
            "Do Not Disturb is ${onOff(command.on)}."
        }
        is Command.BrightnessSet -> setBrightness(command.percent)
        is Command.BrightnessStep -> {
            val current = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100 / 255
            setBrightness(current + if (command.up) 25 else -25)
        }
        is Command.AutoRotate -> {
            Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (command.on) 1 else 0)
            "Auto-rotate is ${onOff(command.on)}."
        }
        is Command.MediaControl -> media(command.action)
        is Command.Switch -> switch(command.toggle, command.on)

        Command.ReadNotifications -> NotificationReader.instance?.summary() ?: "I can't reach your notifications yet. Try again in a moment."
        Command.ClearNotifications -> NotificationReader.instance?.let { it.cancelAllNotifications(); "Cleared." } ?: "I can't reach your notifications yet. Try again in a moment."

        is Command.Move -> if (screen.move(command.move)) moved(command.move) else "That didn't work on this screen."
        is Command.Tap -> screen.tap(command.label)?.let { "Tapped $it." } ?: if (screen.hiddenByAndroid()) HIDDEN else "I can't see \"${command.label}\" on the screen."
        is Command.TypeText -> if (screen.hiddenByAndroid()) HIDDEN else screen.type(command.text) ?: "Typed."

        Command.ReadScreen -> if (screen.hiddenByAndroid()) HIDDEN else screen.words().ifBlank { "I can't see any words on this screen." }

        is Command.ShowPermissions ->
            if (command.app == null) { show(Intent("android.intent.action.MANAGE_PERMISSIONS").takeIf { it.resolveActivity(packages) != null } ?: Intent(Settings.ACTION_PRIVACY_SETTINGS)); "Here are your app permissions." }
            else { show(details(command.app)); "Here's ${label(command.app)}. Its permissions are under Permissions." }
        is Command.ListPermissions -> listPermissions(command.app)
        is Command.WhoCanUse -> whoCanUse(command.permission)
        is Command.ChangePermission -> changePermission(command)

        Command.TellTime -> "It's ${LocalDateTime.now().let { Times.spoken(it.hour, it.minute) }}."
        Command.TellDate -> "It's ${LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))}."
        Command.TellBattery -> context.getSystemService(BatteryManager::class.java).let {
            "Battery is at ${it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} percent" + if (it.isCharging) " and charging." else "."
        }
        Command.TellStorage -> StatFs(Environment.getDataDirectory().path).let { "You have ${gigabytes(it.availableBytes)} free out of ${gigabytes(it.totalBytes)}." }
        Command.TellConnection -> connection()
        else -> "I don't know how to do that yet."
    }

    // Calls and messages

    private val telecom get() = context.getSystemService(TelecomManager::class.java)

    @Suppress("MissingPermission") // blocker() has already checked.
    private fun dial(command: Command.DialNumber): String {
        val uri = Uri.fromParts("tel", command.number, null)
        val emergency = runCatching { context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(command.number) }.getOrDefault(false)
        if (emergency) {
            // Android only lets the phone app itself place emergency calls.
            if (keyguard.isKeyguardLocked) return "Android doesn't let me place emergency calls. Use the Emergency button on your lock screen now."
            show(Intent(Intent.ACTION_DIAL, uri))
            return "Android doesn't let me place emergency calls. The number is ready, press the call button now."
        }
        telecom.placeCall(uri, Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, command.speaker) })
        return "Calling ${command.name}."
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun answer(): String {
        if (audio.mode != AudioManager.MODE_RINGTONE) return "Nobody is calling right now."
        telecom.acceptRingingCall()
        return ""
    }

    private fun sendSms(command: Command.SendSms): String {
        if (!packages.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return "This device can't send text messages."
        @Suppress("DEPRECATION")
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        val parts = sms.divideMessage(command.body)
        val action = "${context.packageName}.SMS_SENT"
        val results = CountDownLatch(parts.size)
        var failed = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (resultCode != Activity.RESULT_OK) failed = true
                results.countDown()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, IntentFilter(action))
        try {
            val sent = parts.indices.map { PendingIntent.getBroadcast(context, it, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE) }
            sms.sendMultipartTextMessage(command.number, null, parts, ArrayList(sent), null)
            val answered = results.await(12, TimeUnit.SECONDS)
            return when {
                failed -> "The text to ${command.name} didn't go through. Check your signal."
                answered -> "Sent to ${command.name}."
                else -> "I've handed the text to your phone, but it hasn't confirmed sending it yet."
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    /** WhatsApp has no way to send for another app, so this fills in the chat and presses its Send button. */
    private fun sendWhatsApp(command: Command.SendWhatsApp): String {
        val app = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { packages.getLaunchIntentForPackage(it) != null } ?: return "WhatsApp isn't installed."
        val phones = context.getSystemService(TelephonyManager::class.java)
        val country = listOf(phones.simCountryIso, phones.networkCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }.orEmpty().uppercase()
        val number = PhoneNumberUtils.formatNumberToE164(command.number, country) ?: return "${command.name}'s number needs its country code before I can use it on WhatsApp."
        show(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${number.removePrefix("+")}?text=${Uri.encode(command.body)}")).setPackage(app))
        val pressed = ScreenControl.instance?.tapExactly("send", timeoutMs = 9_000, inside = app) == true
        return if (pressed) "Sent to ${command.name} on WhatsApp." else "Your message to ${command.name} is ready in WhatsApp. Press send."
    }

    // Music, calendar and connection

    private fun play(command: Command.Play): String {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, command.query).setPackage(command.app)
        if (intent.resolveActivity(packages) != null) {
            show(intent)
            return "Looking for ${command.query}" + (command.app?.let { " in ${label(it)}" } ?: "") + "." + ifOffline()
        }
        if (command.app != null) {
            show(packages.getLaunchIntentForPackage(command.app)!!)
            return "${label(command.app)} doesn't let me choose what to play, so I've opened it."
        }
        return act(Command.SearchIn(SearchPlace.YOUTUBE, command.query))
    }

    private fun agenda(day: LocalDate): String {
        val zone = ZoneId.systemDefault()
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        // All-day events are stored in UTC, so look a day either side and sort out which ones really fall on this day.
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("${from - DAY}").appendPath("${to + DAY}").build()
        val columns = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY)
        val events = context.contentResolver.query(uri, columns, "${CalendarContract.Instances.VISIBLE} = 1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val title = c.getString(0)?.ifBlank { null } ?: "Something without a title"
                    val begin = Instant.ofEpochMilli(c.getLong(1))
                    val end = c.getLong(2)
                    if (c.getInt(3) == 1) {
                        val first = begin.atZone(ZoneOffset.UTC).toLocalDate()
                        val last = Instant.ofEpochMilli(end).atZone(ZoneOffset.UTC).toLocalDate()
                        if (!day.isBefore(first) && day.isBefore(last)) add("$title, all day")
                    } else if (c.getLong(1) < to && end > from) add("$title, " + begin.atZone(zone).let { if (it.toLocalDate() == day) "at ${Times.spoken(it.hour, it.minute)}" else "from the day before" })
                }
            }
        }.orEmpty().distinct()
        val name = when (day) {
            LocalDate.now() -> "today"
            LocalDate.now().plusDays(1) -> "tomorrow"
            else -> "on ${day.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))}"
        }
        if (events.isEmpty()) return "There's nothing on your calendar $name."
        val more = if (events.size > 8) " And ${events.size - 8} more." else ""
        return "You have ${if (events.size == 1) "one thing" else "${events.size} things"} $name. ${events.take(8).joinToString(". ")}.$more"
    }

    private fun network() = context.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }

    private fun ifOffline() = if (network()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) "" else " You're offline, so it may not load."

    private fun connection(): String {
        val now = network() ?: return "You're offline."
        val how = when {
            now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "a network"
        }
        return if (now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "You're online with $how." else "You're connected to $how, but the internet isn't answering."
    }

    private fun gigabytes(bytes: Long) = "%.0f gigabytes".format(Locale.ENGLISH, bytes / 1e9)

    // Phone controls

    private fun flashlight(on: Boolean): String {
        val cameras = context.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return "This phone has no flashlight."
        cameras.setTorchMode(id, on)
        return "Flashlight ${onOff(on)}."
    }

    private fun setVolume(level: Int): String {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val wanted = level.coerceIn(0, max)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, AudioManager.FLAG_SHOW_UI)
        return if (wanted == 0) "Muted." else "Volume at ${wanted * 100 / max} percent."
    }

    private fun setBrightness(percent: Int): String {
        val p = percent.coerceIn(3, 100)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, p * 255 / 100)
        return "Brightness at $p percent."
    }

    private fun media(action: Media): String {
        val key = when (action) {
            Media.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            Media.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            Media.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            Media.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        if (action == Media.PLAY) {
            repeat(10) { if (audio.isMusicActive) return ""; Thread.sleep(200) }
            return "No music app answered. Open one first, then say play."
        }
        return if (action == Media.PAUSE) "Paused." else ""
    }

    /**
     * Apps can't flip these switches directly, so Nova taps them like you would. Recent Android versions hide the Wi-Fi,
     * Bluetooth and airplane settings pages from assistants, but not the internet panel or Quick Settings.
     */
    private fun switch(toggle: Toggle, on: Boolean): String {
        val (page, labels) = when (toggle) {
            Toggle.WIFI -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY to arrayOf("wi-fi", "use wi-fi", "wifi", "wlan")
            Toggle.MOBILE_DATA -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY to arrayOf("mobile data", "cellular data")
            Toggle.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS to arrayOf("use bluetooth", "bluetooth")
            Toggle.AIRPLANE -> Settings.ACTION_AIRPLANE_MODE_SETTINGS to arrayOf("airplane mode", "aeroplane mode", "flight mode")
            Toggle.HOTSPOT -> "android.settings.TETHER_SETTINGS" to arrayOf("wi-fi hotspot", "use wi-fi hotspot", "mobile hotspot", "personal hotspot")
            Toggle.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to arrayOf("use location", "location", "location access")
            Toggle.NFC -> Settings.ACTION_NFC_SETTINGS to arrayOf("use nfc", "nfc")
            Toggle.BATTERY_SAVER -> Settings.ACTION_BATTERY_SAVER_SETTINGS to arrayOf("use battery saver", "battery saver", "power saving")
            Toggle.DARK_MODE -> Settings.ACTION_DISPLAY_SETTINGS to arrayOf("dark theme", "dark mode")
        }
        val name = toggle.spoken
        val done = "${name.replaceFirstChar { it.uppercase() }} is ${onOff(on)}."
        fun open() = show(Intent(page).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val hands = ScreenControl.instance
        if (hands == null) {
            open()
            return "I've opened the page for $name. Turn on Screen control in my app and I can flip the switch for you."
        }
        if (toggle == Toggle.BLUETOOTH || toggle == Toggle.AIRPLANE) {
            hands.move(ScreenMove.QUICK_SETTINGS)
            Thread.sleep(700)
            val worked = hands.flip(on, *labels, timeoutMs = 4_000, scroll = false)
            hands.closeShade()
            if (worked == true) return done
        }
        open()
        Thread.sleep(500)
        return when (hands.flip(on, *labels)) {
            true -> { hands.move(ScreenMove.BACK); done }
            false -> "I tapped the switch for $name, but it didn't change. Have a look at the screen."
            null -> if (hands.hiddenByAndroid()) "Android doesn't let assistants touch that page. It's open, so tap the $name switch yourself."
            else "I've opened the settings, but couldn't find the $name switch."
        }
    }

    // App permissions

    private fun changePermission(command: Command.ChangePermission): String {
        val app = label(command.app)
        val what = command.permission.spoken
        if (command.permission == AppPermission.NOTIFICATIONS) {
            show(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, command.app))
            Thread.sleep(500)
            if (screen.flip(command.allow, "all $app notifications", "allow notifications", "show notifications") != true) return "I've opened the page, but couldn't change the switch."
            screen.move(ScreenMove.BACK)
            return "$app ${if (command.allow) "can" else "can no longer"} send notifications."
        }
        val info = info(command.app)
        val names = androidNames(command.permission).filter { it in info.requestedPermissions.orEmpty() }
        if (names.isEmpty()) return "$app never asks for your $what, so there's nothing to change."
        if (names.any { granted(info, it) } == command.allow) return "$app ${if (command.allow) "can already" else "already can't"} use your $what."

        show(details(command.app))
        Thread.sleep(500)
        if (!screen.tapThrough("permissions", "app permissions")) return "I've opened $app's settings, but couldn't find Permissions."
        val choice = if (command.allow) "Allow" else "Don't allow"
        if (!screen.tapExactly(*pageLabels(command.permission), timeoutMs = 8_000, scroll = true)) {
            return if (screen.hiddenByAndroid()) "Android doesn't let assistants change permissions. I've opened $app's list, so tap ${pageLabels(command.permission).first()}, then $choice."
            else "I've opened $app's permissions, but couldn't find $what."
        }
        if (command.allow) screen.tapExactly("allow only while using the app", "allow", "allow all the time", "always allow all", "allow all")
        else screen.tapExactly("don't allow", "deny")
        fun changed() = info(command.app).let { now -> names.any { granted(now, it) } == command.allow }
        for (attempt in 1..6) {
            if (changed()) break
            // Built-in and older apps get an extra "are you sure" box.
            if (command.allow) Thread.sleep(500) else screen.tapExactly("don't allow anyway", "deny anyway", timeoutMs = 700)
        }
        if (!changed()) return "Android wouldn't let me make that change. The page for $app is open, so tap $choice yourself."
        repeat(3) { screen.move(ScreenMove.BACK); Thread.sleep(350) }
        return "Done. $app ${if (command.allow) "can now" else "can no longer"} use your $what."
    }

    private fun listPermissions(app: String): String {
        val info = info(app)
        val has = AppPermission.entries.filter { p -> androidNames(p).any { granted(info, it) } }.map { it.spoken }
        return if (has.isEmpty()) "${label(app)} has no sensitive permissions." else "${label(app)} can use your ${sentence(has)}."
    }

    private fun whoCanUse(permission: AppPermission): String {
        val names = androidNames(permission)
        val who = apps().filter { app -> runCatching { info(app.packageName) }.getOrNull()?.let { i -> names.any { granted(i, it) } } == true }.map { it.label }.sorted()
        return when {
            who.isEmpty() -> "None of your apps can use your ${permission.spoken}."
            who.size > 8 -> "${who.size} apps can use your ${permission.spoken}, including ${sentence(who.take(8))}."
            else -> "${sentence(who)} can use your ${permission.spoken}."
        }
    }

    private fun info(app: String): PackageInfo = packages.getPackageInfo(app, PackageManager.GET_PERMISSIONS)

    private fun granted(info: PackageInfo, permission: String): Boolean {
        val i = info.requestedPermissions?.indexOf(permission) ?: return false
        return i >= 0 && info.requestedPermissionsFlags!![i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
    }

    private fun androidNames(permission: AppPermission): List<String> = when (permission) {
        AppPermission.CAMERA -> listOf(Manifest.permission.CAMERA)
        AppPermission.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
        AppPermission.LOCATION -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        AppPermission.CONTACTS -> listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        AppPermission.PHONE -> listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
        AppPermission.SMS -> listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
        AppPermission.CALENDAR -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        AppPermission.PHOTOS -> listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", Manifest.permission.READ_EXTERNAL_STORAGE)
        AppPermission.NOTIFICATIONS -> listOf("android.permission.POST_NOTIFICATIONS")
    }

    private fun pageLabels(permission: AppPermission) = when (permission) {
        AppPermission.PHOTOS -> arrayOf("photos and videos", "files and media", "files", "storage")
        else -> arrayOf(permission.spoken.lowercase())
    }

    // Helpers

    private val screen get() = ScreenControl.instance ?: throw IllegalStateException("Screen control is off")

    private fun show(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun details(app: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$app")).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)

    private fun label(app: String) = packages.getApplicationLabel(packages.getApplicationInfo(app, 0)).toString()

    private fun navigate(place: String): String {
        val turnByTurn = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(place)}"))
        val map = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(place)}"))
        val intent = listOf(turnByTurn, map).firstOrNull { it.resolveActivity(packages) != null } ?: return "You don't have a maps app installed."
        show(intent)
        return "Finding $place." + ifOffline()
    }

    private fun page(page: SettingsPage) = when (page) {
        SettingsPage.MAIN -> Settings.ACTION_SETTINGS
        SettingsPage.WIFI -> Settings.ACTION_WIFI_SETTINGS
        SettingsPage.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
        SettingsPage.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
        SettingsPage.SOUND -> Settings.ACTION_SOUND_SETTINGS
        SettingsPage.BATTERY -> Intent.ACTION_POWER_USAGE_SUMMARY
        SettingsPage.STORAGE -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
        SettingsPage.APPS -> Settings.ACTION_APPLICATION_SETTINGS
        SettingsPage.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        SettingsPage.SECURITY -> Settings.ACTION_SECURITY_SETTINGS
        SettingsPage.ACCESSIBILITY -> Settings.ACTION_ACCESSIBILITY_SETTINGS
        SettingsPage.DATE -> Settings.ACTION_DATE_SETTINGS
        SettingsPage.LANGUAGE -> Settings.ACTION_LOCALE_SETTINGS
        SettingsPage.NETWORK -> Settings.ACTION_WIRELESS_SETTINGS
    }

    private fun moved(move: ScreenMove) = when (move) {
        ScreenMove.SCREENSHOT -> "Screenshot taken."
        ScreenMove.LOCK -> "Locked."
        else -> "" // You can see it happen.
    }

    private fun spokenMoment(at: LocalDateTime): String {
        val time = Times.spoken(at.hour, at.minute)
        return when (at.toLocalDate()) {
            LocalDate.now() -> "at $time"
            LocalDate.now().plusDays(1) -> "tomorrow at $time"
            else -> "on ${at.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))} at $time"
        }
    }

    private fun spokenDays(days: Set<DayOfWeek>) = when {
        days.isEmpty() -> ""
        days.size == 7 -> " every day"
        days == DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY -> " every weekday"
        days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> " every weekend"
        else -> " every " + sentence(days.sorted().map { d -> d.name.lowercase().replaceFirstChar { it.uppercase() } })
    }

    private fun onOff(on: Boolean) = if (on) "on" else "off"
    private fun sentence(items: List<String>) = if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + " and " + items.last()

    private companion object {
        const val TAG = "NovaPhone"
        const val DAY = 86_400_000L
        const val HIDDEN = "Android hides this page from apps like me, so you'll need to do that yourself."
    }
}

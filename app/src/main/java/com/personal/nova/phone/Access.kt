package com.personal.nova.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.personal.nova.nlu.Command
import com.personal.nova.nlu.Power

/** Everything Android makes the user approve, in the order that matters. */
enum class Access(val title: String, val why: String, val essential: Boolean, val permissions: List<String> = emptyList()) {
    MICROPHONE("Microphone", "To hear you. Audio is processed on this phone and never saved.", true, listOf(Manifest.permission.RECORD_AUDIO)),
    ALERTS("Show notifications", "Android requires a visible notification while Nova listens. Also used for timers and reminders.", true,
        if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()),
    ASSISTANT("Default assistant", "Lets Nova start by itself after a restart and open apps from the background. Replaces your current assistant.", true),
    BATTERY("Unrestricted battery", "Stops Android from putting Nova to sleep.", true),
    CONTACTS("Contacts", "To find the person you want to call, text or email.", false, listOf(Manifest.permission.READ_CONTACTS)),
    PHONE("Phone", "To place, answer and end calls.", false, listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)),
    SMS("Send SMS", "To send text messages you dictate. Nova can't read your texts with this.", false, listOf(Manifest.permission.SEND_SMS)),
    CALENDAR("Calendar", "To tell you what is on your calendar.", false, listOf(Manifest.permission.READ_CALENDAR)),
    SCREEN("Screen control", "Accessibility access, to go back, scroll, tap, type and flip switches for you. It can see what is on screen.", false),
    NOTIFICATIONS("Read notifications", "To read your notifications out loud.", false),
    WRITE_SETTINGS("Change brightness", "To set screen brightness and rotation.", false),
    DO_NOT_DISTURB("Silent mode", "To switch silent mode and Do Not Disturb.", false);

    fun granted(context: Context): Boolean = when (this) {
        ASSISTANT -> context.getSystemService(RoleManager::class.java).let { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && it.isRoleHeld(RoleManager.ROLE_ASSISTANT) }
        BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        SCREEN -> ScreenControl.enabledInSettings(context)
        NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, NotificationReader::class.java))
        WRITE_SETTINGS -> Settings.System.canWrite(context)
        DO_NOT_DISTURB -> context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        else -> permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    /** The system screen where the user can turn this on or off. */
    @SuppressLint("BatteryLife") // Nova has to listen all the time, which is exactly what this exemption is for.
    fun settings(context: Context): Intent {
        val self = Uri.parse("package:${context.packageName}")
        return when (this) {
            ASSISTANT -> Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
            BATTERY -> if (granted(context)) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self)
            SCREEN -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            NOTIFICATIONS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, self)
            DO_NOT_DISTURB -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self)
        }
    }

    companion object {
        /** What a command can't work without. */
        fun neededFor(command: Command): List<Access> = when (command) {
            is Command.Call -> if (command.target == null || command.target.any { it.isLetter() }) listOf(CONTACTS, PHONE) else listOf(PHONE)
            is Command.DialNumber, Command.AnswerCall, Command.EndCall -> listOf(PHONE)
            is Command.Text -> if (command.whatsApp) listOf(CONTACTS) else listOf(CONTACTS, SMS)
            is Command.Email, is Command.TellNumber -> listOf(CONTACTS)
            is Command.Agenda -> listOf(CALENDAR)
            is Command.SendSms -> listOf(SMS)
            Command.ReadNotifications, Command.ClearNotifications -> listOf(NOTIFICATIONS)
            is Command.Move, is Command.Tap, is Command.TypeText, is Command.ChangePermission, Command.ReadScreen -> listOf(SCREEN)
            is Command.BrightnessSet, is Command.BrightnessStep, is Command.AutoRotate -> listOf(WRITE_SETTINGS)
            is Command.DoNotDisturb, is Command.SetRinger -> listOf(DO_NOT_DISTURB)
            else -> emptyList()
        }

        /** Commands that show another screen. Android only allows that from the background with one of these. */
        fun opensScreen(command: Command) = command is Command.LaunchPackage || command is Command.OpenCamera || command is Command.Navigate ||
            command is Command.WebSearch || command is Command.OpenSettings || command is Command.Switch || command is Command.ShowPermissions ||
            command is Command.ChangePermission || command == Command.ShowAlarms || command is Command.SetAlarm ||
            command is Command.SearchIn || command is Command.OpenSite || command is Command.Play || command is Command.Uninstall || command is Command.SendWhatsApp ||
            command is Command.DraftEmail || command is Command.AddEvent

        fun usedBy(power: Power): List<Access> = when (power) {
            Power.CALLS -> listOf(CONTACTS, PHONE)
            Power.MESSAGES -> listOf(CONTACTS, SMS)
            Power.APPS -> listOf(ASSISTANT)
            Power.TIME -> listOf(ALERTS, CALENDAR)
            Power.DEVICE -> listOf(WRITE_SETTINGS, DO_NOT_DISTURB)
            Power.NOTIFICATIONS -> listOf(NOTIFICATIONS)
            Power.SCREEN, Power.PERMISSIONS -> listOf(SCREEN)
        }
    }
}

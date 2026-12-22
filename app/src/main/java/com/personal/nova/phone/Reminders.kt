package com.personal.nova.phone

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import com.personal.nova.R
import com.personal.nova.core.Store
import com.personal.nova.ui.MainActivity
import com.personal.nova.voice.AssistantService

/** Timers and reminders. They fire on time even if Nova isn't listening, and survive a restart. */
object Reminders {
    fun add(context: Context, what: String, at: Long, isTimer: Boolean) {
        val store = Store(context)
        val id = (store.reminders.maxOfOrNull { it.id } ?: 0) + 1
        val reminder = Store.Reminder(id, what, at, isTimer)
        store.reminders += reminder
        schedule(context, reminder)
    }

    fun cancel(context: Context, timers: Boolean): Int {
        val store = Store(context)
        val (gone, kept) = store.reminders.partition { it.isTimer == timers }
        gone.forEach { context.getSystemService(AlarmManager::class.java).cancel(pending(context, it.id)) }
        store.reminders = kept
        return gone.size
    }

    /** Android forgets alarms on restart, so they are set again. Anything missed goes off straight away. */
    fun restore(context: Context) = Store(context).reminders.forEach { schedule(context, it) }

    private fun schedule(context: Context, reminder: Store.Reminder) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val exact = android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.at, pending(context, reminder.id))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.at, pending(context, reminder.id))
    }

    private fun pending(context: Context, id: Int) = PendingIntent.getBroadcast(
        context, id, Intent(context, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        manager.createNotificationChannel(NotificationChannel("timers", "Timers", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), sound)
            enableVibration(true)
        })
        manager.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH))
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        val reminder = store.reminders.find { it.id == intent.getIntExtra("id", -1) } ?: return
        store.reminders = store.reminders - reminder
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, if (reminder.isTimer) "timers" else "reminders")
            .setSmallIcon(R.drawable.ic_nova).setContentTitle(if (reminder.isTimer) "Timer finished" else "Reminder")
            .setContentText(reminder.what).setContentIntent(open).setAutoCancel(true).setCategory(Notification.CATEGORY_ALARM).build()
        if (reminder.isTimer) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        context.getSystemService(NotificationManager::class.java).notify(1_000 + reminder.id, notification)
        if (!reminder.isTimer) AssistantService.announce("Reminder: ${reminder.what}")
    }
}

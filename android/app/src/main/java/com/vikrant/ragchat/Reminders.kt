package com.vikrant.ragchat

import android.app.*
import android.content.*
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

object Reminders {
    private const val WEEK = 7 * 86_400_000L
    private const val TIME = "(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?"
    private const val DAY = "(sunday|monday|tuesday|wednesday|thursday|friday|saturday|day)"
    private val days = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private const val HELP = "Try:\nremind me in 20 minutes to drink water\nremind me tomorrow at 6 pm to submit lab file\n" +
        "remind me every day at 7:00 to revise\nclass monday 9:00 DBMS\nreminders\ncancel 1"

    private fun prefs(c: Context) = c.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private fun load(c: Context): MutableList<JSONObject> {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        return MutableList(a.length()) { a.getJSONObject(it) }
    }
    private fun save(c: Context, list: List<JSONObject>) =
        prefs(c).edit().putString("list", JSONArray(list).toString()).apply()
    private fun show(t: Long) = SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(t))

    private fun pending(c: Context, id: Int) = PendingIntent.getBroadcast(
        c, id, Intent(c, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(c: Context, r: JSONObject) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = pending(c, r.getInt("id"))
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.getLong("at"), pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.getLong("at"), pi)
    }

    // Returns a reply if the message is a reminder command, otherwise null
    fun handle(c: Context, msg: String): String? {
        val q = msg.trim().lowercase()
        val list = load(c)
        if (q == "reminders") return if (list.isEmpty()) "No reminders yet." else
            list.mapIndexed { i, r -> "${i + 1}. ${r.getString("text")} (${show(r.getLong("at"))})" }.joinToString("\n")
        Regex("cancel (\\d+)").matchEntire(q)?.let { m ->
            val r = list.getOrNull(m.groupValues[1].toInt() - 1) ?: return "No reminder with that number."
            c.getSystemService(AlarmManager::class.java).cancel(pending(c, r.getInt("id")))
            list.remove(r); save(c, list)
            return "Cancelled: ${r.getString("text")}"
        }
        val isClass = Regex("class $DAY .*").matches(q)
        if (!q.startsWith("remind me") && !isClass) return null

        fun add(at: Long, repeat: Long, text: String): String {
            val r = JSONObject().put("id", (System.currentTimeMillis() % 1_000_000_000).toInt())
                .put("at", at).put("repeat", repeat).put("text", text)
            list.add(r); save(c, list); schedule(c, r)
            return "Reminder set for ${show(at)}" + if (repeat == WEEK) ", every week." else if (repeat > 0) ", every day." else "."
        }

        Regex("remind me in (\\d{1,4}) (min|minute|minutes|hour|hours|hr|hrs) (?:to )?(.+)").matchEntire(q)?.let {
            val (n, unit, text) = it.destructured
            val ms = if (unit.startsWith("h")) 3_600_000L else 60_000L
            return add(System.currentTimeMillis() + n.toLong() * ms, 0, text)
        }

        var day = ""; var every = false
        val h: String; val min: String; val half: String; val text: String
        val a = Regex("(?:remind me (?:(every|on) )?(?:$DAY |(today|tomorrow) )?at|class $DAY(?: at)?) $TIME (?:to )?(.+)").matchEntire(q)
        if (a != null) {
            val g = a.groupValues
            every = g[1] == "every" || isClass
            day = g[2] + g[3] + g[4]
            h = g[5]; min = g[6]; half = g[7]; text = g[8]
        } else {
            val g = Regex("remind me to (.+) at $TIME").matchEntire(q)?.groupValues ?: return HELP
            text = g[1]; h = g[2]; min = g[3]; half = g[4]
        }
        var hour = h.toInt()
        val minute = min.ifEmpty { "0" }.toInt()
        if (half.isNotEmpty()) hour = hour % 12 + if (half == "pm") 12 else 0
        if (hour > 23 || minute > 59) return HELP

        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour); cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        if (isClass) cal.add(Calendar.MINUTE, -10)
        val weekday = days.indexOf(day) + 1
        if (day == "tomorrow") cal.add(Calendar.DATE, 1)
        if (weekday > 0) {
            // weekday of the class itself, not of the 10-minute-early alert
            val shift = if (isClass && hour == 0 && minute < 10) 1 else 0
            while ((cal.get(Calendar.DAY_OF_WEEK) - 1 + shift) % 7 + 1 != weekday) cal.add(Calendar.DATE, 1)
        }
        val repeat = if (!every) 0L else if (weekday > 0) WEEK else 86_400_000L
        while (cal.timeInMillis <= System.currentTimeMillis())
            cal.add(Calendar.DATE, if (weekday > 0) 7 else 1)
        val label = if (isClass) "$text class at $hour:${"%02d".format(minute)}" else text
        return add(cal.timeInMillis, repeat, label)
    }

    fun fire(c: Context, id: Int) {
        val list = load(c)
        val r = list.find { it.getInt("id") == id } ?: return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("remind", "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(id, Notification.Builder(c, "remind").setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Reminder").setContentText(r.getString("text"))
            .setContentIntent(open).setAutoCancel(true).build())
        if (r.getLong("repeat") > 0) {
            r.put("at", r.getLong("at") + r.getLong("repeat")); schedule(c, r)
        } else list.remove(r)
        save(c, list)
    }

    // Alarms are lost on reboot, so set them again
    fun restore(c: Context) {
        val list = load(c)
        list.forEach { r ->
            val step = r.getLong("repeat")
            while (step > 0 && r.getLong("at") <= System.currentTimeMillis()) r.put("at", r.getLong("at") + step)
            schedule(c, r)
        }
        save(c, list)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("id")) Reminders.fire(context, intent.getIntExtra("id", 0))
        else Reminders.restore(context)
    }
}

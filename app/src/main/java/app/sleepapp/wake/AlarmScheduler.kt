package app.sleepapp.wake

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.sleepapp.MainActivity
import app.sleepapp.service.SleepTrackerService

/**
 * Backup system alarm at the wake time. It does not depend on the tracking service, so the
 * alarm still goes off if Android killed tracking during the night. Using setAlarmClock also
 * shows the alarm icon in the status bar.
 */
object AlarmScheduler {
    private const val REQ = 42

    fun scheduleBackup(ctx: Context, wakeMs: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(
            ctx, REQ + 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(wakeMs, show), backupIntent(ctx))
    }

    fun cancelBackup(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(backupIntent(ctx))
    }

    private fun backupIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, REQ, Intent(ctx, BackupAlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
}

class BackupAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Exact alarms set with setAlarmClock may start a foreground service from the background.
        ContextCompat.startForegroundService(
            context,
            Intent(context, SleepTrackerService::class.java).setAction(SleepTrackerService.ACTION_BACKUP_ALARM)
        )
    }
}

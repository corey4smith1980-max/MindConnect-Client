package com.ismartcoding.plain.permissions

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ismartcoding.plain.agent.AccessReminders

/** Runs every 6 hours: if any access is still denied or was cancelled, posts the re-request reminder. */
class AccessReminderWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { AccessReminders.onPeriodicCheck(applicationContext) }
        return Result.success()
    }
}

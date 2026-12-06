package com.ismartcoding.plain.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ismartcoding.plain.features.settings.MindCoreUpdateChecks
import java.io.IOException

class MindCoreUpdateWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            MindCoreUpdateChecks.poll()
            Result.success()
        } catch (error: IOException) {
            Result.retry()
        } catch (_: Exception) {
            Result.success()
        }
    }
}

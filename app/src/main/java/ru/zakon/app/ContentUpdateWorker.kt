package ru.zakon.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

internal data class ContentUpdateStatus(
    val lastAttemptAt: Long,
    val success: Boolean,
    val message: String
)

internal object ContentUpdateScheduler {
    private const val PREFS = "zakon_content_update_state"
    private const val PERIODIC_WORK = "zakon-content-periodic"
    private const val STARTUP_WORK = "zakon-content-startup"

    fun schedule(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("scheduled", false)) return
        prefs.edit().putBoolean("scheduled", true).apply()
        val workManager = WorkManager.getInstance(context)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val periodic = PeriodicWorkRequestBuilder<ContentUpdateWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val startup = OneTimeWorkRequestBuilder<ContentUpdateWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniqueWork(STARTUP_WORK, ExistingWorkPolicy.KEEP, startup)
    }

    fun lastStatus(context: Context): ContentUpdateStatus? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val time = prefs.getLong("last_attempt_at", 0L)
        if (time <= 0L) return null
        return ContentUpdateStatus(
            lastAttemptAt = time,
            success = prefs.getBoolean("last_success", false),
            message = prefs.getString("last_message", "") ?: ""
        )
    }

    internal fun record(context: Context, success: Boolean, message: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("last_attempt_at", System.currentTimeMillis())
            .putBoolean("last_success", success)
            .putString("last_message", message.take(500))
            .apply()
    }
}

class ContentUpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val store = LegalStore.getInstance(applicationContext)
        return try {
            val message = performContentUpdate(applicationContext, store, force = false)
            ContentUpdateScheduler.record(applicationContext, true, message)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: java.io.FileNotFoundException) {
            ContentUpdateScheduler.record(applicationContext, false, failure.localizedMessage ?: "Файл не найден")
            Result.failure()
        } catch (failure: Exception) {
            val message = failure.localizedMessage ?: "Ошибка обновления правовой базы"
            ContentUpdateScheduler.record(applicationContext, false, message)
            // Only transient network failures are worth retrying; bad signatures fail fast.
            if (failure is java.io.IOException && runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

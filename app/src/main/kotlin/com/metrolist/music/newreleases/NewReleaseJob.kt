/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Runs the release check in the background. A job rather than QueueSyncAlarm's kind of alarm: it
 * waits for a network, survives a restart, gets minutes instead of ten seconds, and Android can
 * put it with other work, as nothing here has to be on time.
 */
@AndroidEntryPoint
class NewReleaseJob : JobService() {
    @Inject
    lateinit var newReleases: NewReleases

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null
    private var syncing: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == SYNC_JOB_ID) {
            syncing =
                scope.launch {
                    val done = runCatching { newReleases.syncOnly() }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
                    // If not, Android tries again, waiting longer each time.
                    jobFinished(params, !done)
                }
            return true
        }
        work =
            scope.launch {
                var nextIn = NewReleaseState.BETWEEN_RUNS_MS
                try {
                    nextIn = newReleases.run(force = params.extras.getBoolean(FORCE))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Release check failed")
                    nextIn = NewReleaseState.ROUND_EVERY_MS / 4
                }
                // In this order: setting a job stops a running one with the same id.
                jobFinished(params, false)
                schedule(this@NewReleaseJob, nextIn)
            }
        return true
    }

    /** Android wants the time back, or the network is gone: the rest of the round waits. */
    override fun onStopJob(params: JobParameters): Boolean {
        if (params.jobId == SYNC_JOB_ID) {
            syncing?.cancel()
            return true
        }
        work?.cancel()
        schedule(this, NewReleaseState.BETWEEN_RUNS_MS)
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NewReleases"
        private const val JOB_ID = 280
        private const val SYNC_JOB_ID = 281
        private const val FORCE = "force"

        /** The first round waits a little, so as not to compete with the app's first start. */
        private const val SOONEST_MS = 60_000L

        /** Called at each app start: sets the next run if none is waiting. */
        fun ensureScheduled(context: Context, nextIn: () -> Long) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (jobs.getPendingJob(JOB_ID) == null) schedule(context, nextIn().coerceAtLeast(SOONEST_MS))
        }

        fun runNow(context: Context, newRound: Boolean) = schedule(context, 0, force = newRound)

        /** For a change made offline: sends it as soon as there is a network, without a check. */
        fun syncWhenOnline(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (jobs.getPendingJob(SYNC_JOB_ID) != null) return
            val job =
                JobInfo.Builder(SYNC_JOB_ID, ComponentName(context, NewReleaseJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build()
            runCatching { jobs.schedule(job) }.onFailure { Timber.tag(TAG).w(it, "Could not set the list sync") }
        }

        private fun schedule(context: Context, delayMs: Long, force: Boolean = false) {
            val job =
                JobInfo.Builder(JOB_ID, ComponentName(context, NewReleaseJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setMinimumLatency(delayMs)
                    .setExtras(PersistableBundle().apply { putBoolean(FORCE, force) })
                    .build()
            runCatching { context.getSystemService(JobScheduler::class.java)?.schedule(job) }
                .onFailure { Timber.tag(TAG).w(it, "Could not set the release check") }
        }
    }
}

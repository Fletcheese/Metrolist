/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.utils.ArtistNameAliases
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One notification for everything a round found. Tapping it opens the New releases list. */
class NewReleaseNotifier(private val context: Context) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    /** False without the notification permission (Android 13 and later), or with the app or this channel turned off. */
    fun canNotify(): Boolean {
        createChannel()
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    // canNotify has been asked.
    @SuppressLint("MissingPermission")
    fun show(releases: List<FoundRelease>) {
        createChannel()
        val lines = releases.map { "${it.artistNames()}: ${it.title}" }
        val title = context.resources.getQuantityString(R.plurals.new_releases_found, releases.size, releases.size)
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_NEW_RELEASES)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val id = (System.currentTimeMillis() / 1000).toInt()
        val dismissed =
            PendingIntent.getBroadcast(
                context,
                id,
                Intent(context, NewReleaseDismissedReceiver::class.java)
                    .putExtra(NewReleaseDismissedReceiver.IDS, releases.map { it.id }.toTypedArray()),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        lines.take(MAX_LINES).forEach(style::addLine)
        if (lines.size > MAX_LINES) style.setSummaryText(context.getString(R.string.new_releases_more, lines.size - MAX_LINES))
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.small_icon)
                .setContentTitle(title)
                .setContentText(lines.joinToString())
                .setStyle(style)
                .setContentIntent(open)
                .setDeleteIntent(dismissed)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .build()
        // Each round's own: yesterday's, if still there, keeps what it says.
        manager.notify(TAG, id, notification)
    }

    fun cancel() {
        manager.activeNotifications.filter { it.tag == TAG }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.new_releases),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = context.getString(R.string.new_releases_channel_desc) },
        )
    }

    private companion object {
        const val CHANNEL = "new_releases"
        const val TAG = "new_releases"
        const val MAX_LINES = 6
    }
}

/** He swiped a new-releases notification away. */
@AndroidEntryPoint
class NewReleaseDismissedReceiver : BroadcastReceiver() {
    @Inject
    lateinit var newReleases: NewReleases

    override fun onReceive(context: Context, intent: Intent) {
        val ids = intent.getStringArrayExtra(IDS)?.toSet() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                newReleases.markDismissed(ids)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val IDS = "ids"
    }
}

fun FoundRelease.artistNames(): String = artists.joinToString { ArtistNameAliases.resolve(it.id, it.name) }

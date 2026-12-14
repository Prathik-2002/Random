package com.prathik.duoreader

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Android calls this service for every notification on the phone.
 * It ignores everything except the apps you ticked and reads those aloud.
 */
class ReaderService : NotificationListenerService() {

    private val recent = ArrayDeque<String>()   // avoids reading the same update twice

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = Prefs(this)
        if (!prefs.enabled) return
        if (sbn.packageName !in prefs.targetPackages) return

        val n = sbn.notification ?: return
        // Skip group summaries and silent progress/"working…" updates.
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val label = appLabel(sbn.packageName)
        val text = extractText(n, label) ?: return
        val fingerprint = sbn.key + "|" + text
        if (fingerprint in recent) return
        recent.addLast(fingerprint)
        if (recent.size > 30) recent.removeFirst()

        val spoken = if (prefs.sayAppName) "$label. $text" else text
        Speaker.get(this).say(spoken)
    }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("New notification")

    /** Pulls the readable part out of a notification: newest chat line, big text, or title + text. */
    private fun extractText(n: Notification, appName: String): String? {
        val e = n.extras ?: return null
        // Many apps (Claude Duet included) put their own name in the title; never read that.
        val title = withoutAppName(e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty(), appName)

        // Messaging-style notifications: read only the newest message.
        val messages = e.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!messages.isNullOrEmpty()) {
            val last = messages.last() as? android.os.Bundle
            val body = last?.getCharSequence("text")?.toString()?.trim()
            if (!body.isNullOrEmpty()) return join(title, withoutAppName(body, appName)).ifEmpty { null }
        }

        val body = (e.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        return join(title, withoutAppName(body, appName)).ifEmpty { null }
    }

    /** Removes the app's name when it is the whole text or sits at the start ("Claude Duet: …"). */
    private fun withoutAppName(text: String, appName: String): String {
        if (appName.isBlank() || text.isBlank()) return text
        if (text.equals(appName, true) || appName.contains(text, true)) return ""
        if (text.startsWith(appName, true)) return text.drop(appName.length).trimStart(' ', ':', '-', '·', '|', '.', ',')
        return text
    }

    private fun join(title: String, body: String): String = when {
        title.isEmpty() -> body
        body.isEmpty() -> title
        body.startsWith(title) -> body
        else -> "$title. $body"
    }
}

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

    override fun onListenerConnected() {
        Speaker.get(this).warmUp()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = Prefs(this)
        if (!prefs.enabled) return
        if (sbn.packageName !in prefs.targetPackages) return

        val n = sbn.notification ?: return
        // Skip group summaries and silent progress/"working…" updates.
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val label = appLabel(sbn.packageName)
        val (title, body) = extractParts(n, label)
        val text = removePhrases(shorten(title, body, prefs.readAmount), prefs.skipPhrases)
        if (text.isBlank()) return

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

    /** Title and body of the notification, with the app's own name removed. */
    private fun extractParts(n: Notification, appName: String): Pair<String, String> {
        val e = n.extras ?: return "" to ""
        // Many apps (Claude Duet included) put their own name in the title; never read that.
        val title = withoutAppName(e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty(), appName)

        // Messaging-style notifications: use only the newest message.
        val messages = e.getParcelableArray(Notification.EXTRA_MESSAGES)
        val newest = (messages?.lastOrNull() as? android.os.Bundle)?.getCharSequence("text")?.toString()?.trim()
        val body = newest?.takeIf { it.isNotEmpty() }
            ?: (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()?.trim().orEmpty()

        return title to withoutAppName(body, appName)
    }

    /** Cuts the notification down to the amount chosen in settings. */
    private fun shorten(title: String, body: String, amount: String): String = when (amount) {
        Prefs.READ_MESSAGE -> body.ifEmpty { title }
        Prefs.READ_SENTENCE -> firstSentence(body).ifEmpty { title }
        Prefs.READ_TITLE -> title.ifEmpty { firstSentence(body) }
        else -> join(title, body)
    }

    /** Drops any phrase you listed in settings (case doesn't matter), then tidies leftover punctuation. */
    private fun removePhrases(text: String, phrases: String): String {
        var out = text
        phrases.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { p ->
            out = out.replace(Regex(Regex.escape(p), RegexOption.IGNORE_CASE), " ")
        }
        return out.replace(Regex("\\s+"), " ").replace(Regex("\\s+([.,!?:])"), "$1")
            .trim().trim('.', ',', ':', '-', '·', '|').trim()
    }

    private fun firstSentence(text: String): String {
        val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val sentence = firstLine.split(Regex("(?<=[.!?])\\s+"), limit = 2).first()
        return firstWords(sentence, 25)
    }

    private fun firstWords(text: String, max: Int): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (words.size <= max) words.joinToString(" ") else words.take(max).joinToString(" ") + "…"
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

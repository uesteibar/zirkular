package com.uesteibar.zirkular.push

/** What a push does to the phone's notifications. */
interface PushNotifications {
    fun show(spec: NotificationSpec)
    fun clear(issue: String)
}

/**
 * A push body, from `data.p`, to a notification. Everything is on the phone: the keys are in the store, so
 * opening a push needs neither the server nor the tailnet. Anything it cannot open or does not understand is dropped.
 */
class PushHandler(private val store: PushStore, private val notifications: PushNotifications) {
    suspend fun handle(body: String?) {
        if (body.isNullOrBlank()) return
        val keys = store.load()?.keys ?: return
        val plain = try {
            WebPushCrypto.decryptBase64Url(body, keys)
        } catch (e: PushDecryptException) {
            return
        }
        when (val message = PushPayload.parse(String(plain, Charsets.UTF_8))) {
            is PushMessage.Show -> notifications.show(NotificationRules.specFor(message))
            is PushMessage.Clear -> notifications.clear(message.issue)
            null -> Unit
        }
    }
}

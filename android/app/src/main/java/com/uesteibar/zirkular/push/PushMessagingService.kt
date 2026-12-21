package com.uesteibar.zirkular.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.uesteibar.zirkular.ZirkularApp
import kotlinx.coroutines.runBlocking

/** Firebase hands a push here, with the sealed body in `data.p`; the work is [PushHandler]'s. */
class PushMessagingService : FirebaseMessagingService() {
    private val hub get() = (application as ZirkularApp).push

    override fun onMessageReceived(message: RemoteMessage) {
        // FCM allows this thread a short while, and the keys are local: the work is a store read and a decrypt.
        runBlocking { hub.handler.handle(message.data[DATA_KEY]) }
    }

    override fun onNewToken(token: String) {
        runBlocking { hub.registrar.onNewToken(token) }
    }

    companion object {
        const val DATA_KEY = "p"
    }
}

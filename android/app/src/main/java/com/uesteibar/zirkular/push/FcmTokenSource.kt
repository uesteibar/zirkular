package com.uesteibar.zirkular.push

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** This install's Firebase registration token, or null when Firebase cannot give one. */
class FcmTokenSource(private val context: Context) : PushTokenSource {
    override suspend fun token(): String? =
        PushDebug.tokenOverride(context) ?: suspendCancellableCoroutine { cont ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (cont.isActive) cont.resume(task.takeIf { it.isSuccessful }?.result?.takeIf { it.isNotBlank() })
            }
        }
}

/** Whether Google Play services is on this phone and ready: push through Firebase needs it. */
fun playServicesAvailable(context: Context): Boolean =
    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

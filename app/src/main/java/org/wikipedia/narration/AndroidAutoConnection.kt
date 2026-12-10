package org.wikipedia.narration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.wikipedia.util.log.L

/**
 * Whether the phone is showing on a car's screen through Android Auto. Android Auto publishes this
 * in the same provider and broadcast that the Car App Library's CarConnection reads, so no library
 * is needed for it.
 */
object AndroidAutoConnection {
    private val CONNECTION_URI = "content://androidx.car.app.connection".toUri()
    private const val STATE_COLUMN = "CarConnectionState"
    private const val STATE_PROJECTION = 2
    private const val ACTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"

    fun isProjecting(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext
        return callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    trySend(Unit)
                }
            }
            ContextCompat.registerReceiver(appContext, receiver, IntentFilter(ACTION_UPDATED), ContextCompat.RECEIVER_EXPORTED)
            trySend(Unit)
            awaitClose { appContext.unregisterReceiver(receiver) }
        }
            .map { query(appContext) }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()
    }

    private fun query(context: Context): Boolean {
        return try {
            context.contentResolver.query(CONNECTION_URI, arrayOf(STATE_COLUMN), null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getInt(cursor.getColumnIndexOrThrow(STATE_COLUMN)) == STATE_PROJECTION
            } ?: false
        } catch (e: Exception) {
            // Phones without Android Auto have no such provider.
            L.d("Android Auto connection unavailable: ${e.message}")
            false
        }
    }
}

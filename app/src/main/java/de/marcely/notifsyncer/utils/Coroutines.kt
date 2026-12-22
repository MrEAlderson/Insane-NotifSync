package de.marcely.notifsyncer.utils

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/** A scope whose coroutines fail on their own: logged as [tag], without ending the app or each other. */
fun supervisedScope(tag: String, dispatcher: CoroutineDispatcher): CoroutineScope =
    CoroutineScope(dispatcher + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e(tag, "Uncaught coroutine error", t)
    })

/**
 * Like [onEach], but a failure stays with that one value: thrown further, it would end the
 * collection, and nothing would react to the later ones. Errors too: a method missing on this
 * Android version is a NoSuchMethodError, not an Exception.
 */
fun <T> Flow<T>.onEachSafely(tag: String, what: String, action: suspend (T) -> Unit): Flow<T> = onEach { value ->
    try {
        action(value)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(tag, "Failed to $what", e)
    } catch (e: LinkageError) {
        Log.e(tag, "Failed to $what", e)
    }
}

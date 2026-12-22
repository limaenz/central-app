package br.local.central

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** When the lock closes. It has no Android types, so a plain test can cover it. */
internal class LockRule(val grace: Long = 60_000L) {
    private var left: Long? = null

    fun leave(now: Long) { left = now }

    /** A short trip to another app, such as the photo picker, does not ask again. */
    fun expired(now: Long): Boolean = (left?.let { now - it >= grace } ?: false).also { left = null }
}

/** Optional. The phone checks the person with its own biometrics or PIN, and the app never sees either. */
internal class AppLock(private val app: Context, private val settings: Settings) {
    private val rule = LockRule()
    private var asked = false
    private var prompt: CancellationSignal? = null
    var enabled by mutableStateOf(settings.lock)
        private set
    var locked by mutableStateOf(enabled)
        private set

    /** Without a screen lock there is nobody to ask, and the person must not lose the app. */
    val available: Boolean
        get() = app.getSystemService(KeyguardManager::class.java).isDeviceSecure

    fun onStart() {
        if (rule.expired(SystemClock.elapsedRealtime()) && enabled) {
            locked = true
            asked = false
        }
        if (locked && !available) locked = false
    }

    /** Nobody was asked when Android brought the connection back, so the screen asks before it shows anything. */
    fun close() {
        locked = available
        asked = false
    }

    fun onStop() = rule.leave(SystemClock.elapsedRealtime())

    /** Opens by itself once. After a cancel the button asks again. */
    fun askOnce(activity: Activity) {
        if (asked) return
        asked = true
        unlock(activity)
    }

    fun unlock(activity: Activity) = verify(activity) { locked = false }

    /** Turning it off needs the same proof as opening it. */
    fun toggle(activity: Activity) = verify(activity) {
        enabled = !enabled
        settings.lock = enabled
    }

    fun protect(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!enabled)
        else if (enabled) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Turning the connection on always needs the person, even with the optional lock off. */
    fun authorize(activity: Activity, done: () -> Unit) = verify(activity) {
        locked = false
        done()
    }

    private var waiting: (() -> Unit)? = null

    /** The answer of the credential screen that Android 10 and older show instead of the prompt. */
    fun answered(accepted: Boolean) {
        val done = waiting
        waiting = null
        if (accepted) done?.invoke()
    }

    /** The system asks and shows what is being allowed. Without an answer nothing happens. */
    fun verify(activity: Activity, title: String = activity.getString(R.string.lock_title), description: String? = null, done: () -> Unit) {
        if (!available) {
            Toast.makeText(app, R.string.power_needs_lock, Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            waiting = done
            @Suppress("DEPRECATION")
            activity.startActivityForResult(app.getSystemService(KeyguardManager::class.java)
                .createConfirmDeviceCredentialIntent(title, description) ?: return, CREDENTIAL)
            return
        }
        prompt?.cancel()
        val signal = CancellationSignal().also { prompt = it }
        BiometricPrompt.Builder(activity).setTitle(title).apply { if (description != null) setDescription(description) }
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            .build().authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done()
            })
    }

    companion object { const val CREDENTIAL = 40 }
}

/** Takes the place of the app, so nothing behind it is drawn or readable. */
@Composable
internal fun LockScreen(lock: AppLock, activity: Activity) {
    LaunchedEffect(Unit) { lock.askOnce(activity) }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Glyph(R.drawable.ic_status, Modifier.size(44.dp))
        Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.titleMedium)
        Button({ lock.unlock(activity) }) { Text(stringResource(R.string.lock_open)) }
    }
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.core.content.edit
import com.tailscale.ipn.util.TSLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * TunnelMonitor keeps the tunnel up while "keep connected" is on. It has two parts:
 * - While the process is alive, a check every [CHECK_SECONDS] asks the engine for its real state
 *   and repairs what [TunnelHealth] says is broken.
 * - For when the process is not alive, every check pushes an alarm a little further into the
 *   future. If the process dies the alarm goes off and starts it again. The service also sets a
 *   short alarm when it is destroyed without the user having asked for that.
 *
 * WorkManager's periodic watchdog stays as a last line of defence; its shortest period is 15
 * minutes, which is why it is not the first.
 */
object TunnelMonitor {
  private const val TAG = "TunnelMonitor"

  const val CHECK_SECONDS = 30L
  // How long the process may be silent before the alarm restarts it: two missed checks. An alarm
  // that goes off while the process is alive after all finds the tunnel up and does nothing.
  private const val DEAD_MAN_MILLIS = 2 * CHECK_SECONDS * 1000L
  private const val QUICK_RESTART_MILLIS = 3_000L
  private const val ALARM_WINDOW_MILLIS = 10_000L
  private const val PROBE_TIMEOUT_MILLIS = 10_000L
  // Killing the process is drastic, so do it rarely.
  private const val MIN_PROCESS_RESTART_INTERVAL_MILLIS = 30 * 60 * 1000L

  private const val ACTION_CHECK = "com.tailscale.ipn.ALWAYS_ON_CHECK"
  private const val EXTRA_REASON = "reason"
  private const val REQUEST_DEAD_MAN = 1
  private const val REQUEST_QUICK_RESTART = 2

  private const val PREFS = "tunnel_monitor"
  private const val KEY_LAST_PROCESS_RESTART = "lastProcessRestart"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val tracker = TunnelHealth.Tracker()
  private val probeInFlight = AtomicBoolean(false)
  private var job: Job? = null
  @Volatile private var lastVerdict: TunnelHealth.Verdict? = null

  /** Starts or stops the monitor and its alarm to match the "keep connected" setting. */
  @Synchronized
  fun sync(context: Context) {
    val appContext = context.applicationContext
    if (!AlwaysOn.keepConnected(appContext)) {
      job?.cancel()
      job = null
      cancelAlarm(appContext, REQUEST_DEAD_MAN)
      cancelAlarm(appContext, REQUEST_QUICK_RESTART)
      return
    }
    armDeadMan(appContext)
    if (job?.isActive == true) return
    job = scope.launch {
      while (isActive) {
        delay(CHECK_SECONDS * 1000L)
        try {
          check(appContext)
        } catch (e: Exception) {
          TSLog.w(TAG, "Check failed: $e")
        }
      }
    }
  }

  /**
   * Called when the service goes away. If nobody asked for that, bring it back in a few seconds
   * rather than at the next check.
   */
  fun onServiceGone(context: Context, reason: String) {
    val appContext = context.applicationContext
    if (!AlwaysOn.keepConnected(appContext) || AlwaysOn.userDisconnected(appContext)) return
    setAlarm(appContext, REQUEST_QUICK_RESTART, QUICK_RESTART_MILLIS, reason)
  }

  private suspend fun check(context: Context) {
    val keepConnected = AlwaysOn.keepConnected(context)
    val userDisconnected = AlwaysOn.userDisconnected(context)
    if (keepConnected && !userDisconnected) {
      armDeadMan(context)
    } else {
      // Nothing to bring back, so do not wake the device for it.
      cancelAlarm(context, REQUEST_DEAD_MAN)
    }

    val serviceRequested = IPNService.tunnelRequested
    val wanted = keepConnected && !userDisconnected
    val observation =
        TunnelHealth.Observation(
            keepConnected = keepConnected,
            userDisconnected = userDisconnected,
            // Only worth the system call when the answer is used.
            canStartUnattended =
                wanted && !serviceRequested && AlwaysOn.canStartUnattended(context),
            serviceRequested = serviceRequested,
            // The engine is only asked while a service is up. Asking would otherwise start the
            // engine in a process that was woken for something else.
            engine = if (wanted && serviceRequested) probeEngine() else null,
            interfaceUp = serviceRequested && interfaceUp(),
            online = NetworkChangeCallback.cachedDefaultNetwork != null,
        )
    val verdict = TunnelHealth.verdict(observation)
    if (verdict != lastVerdict) {
      TSLog.d(TAG, "Tunnel health: $verdict")
      lastVerdict = verdict
    }
    act(context, tracker.next(verdict), verdict)
  }

  private fun act(context: Context, action: TunnelHealth.Action, verdict: TunnelHealth.Verdict) {
    when (action) {
      TunnelHealth.Action.None -> {}
      TunnelHealth.Action.Reconnect -> AlwaysOn.reconnect(context, "monitor: $verdict")
      TunnelHealth.Action.RestartTunnel -> {
        TSLog.w(TAG, "Restarting the tunnel: $verdict")
        UninitializedApp.get().restartVPN()
      }
      TunnelHealth.Action.RestartProcess -> restartProcess(context, verdict)
    }
  }

  private fun restartProcess(context: Context, verdict: TunnelHealth.Verdict) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val last = prefs.getLong(KEY_LAST_PROCESS_RESTART, 0L)
    if (!processRestartAllowed(now, last)) {
      TSLog.w(TAG, "Not restarting the process again so soon: $verdict")
      return
    }
    TSLog.e(TAG, "Restarting the process: $verdict")
    // commit, not apply: the process is about to die.
    prefs.edit(commit = true) { putLong(KEY_LAST_PROCESS_RESTART, now) }
    setAlarm(context, REQUEST_QUICK_RESTART, QUICK_RESTART_MILLIS, "process restart: $verdict")
    Process.killProcess(Process.myPid())
  }

  /** Kept free of Android types so it can be unit tested. A clock that went backwards allows it. */
  fun processRestartAllowed(nowMillis: Long, lastMillis: Long): Boolean =
      lastMillis <= 0L ||
          nowMillis < lastMillis ||
          nowMillis - lastMillis >= MIN_PROCESS_RESTART_INTERVAL_MILLIS

  /**
   * Asks the engine for its state. The call is made on its own thread with a time limit on this
   * side as well, because the case being looked for is an engine that never answers.
   */
  private suspend fun probeEngine(): TunnelHealth.Engine {
    // An earlier probe is still waiting for its answer. That is an answer in itself.
    if (!probeInFlight.compareAndSet(false, true)) return TunnelHealth.Engine.Unresponsive
    val result = CompletableDeferred<String?>()
    thread(isDaemon = true, name = "tunnel-probe") {
      try {
        val response =
            App.get()
                .getLibtailscaleApp()
                .callLocalAPI(PROBE_TIMEOUT_MILLIS, "GET", "/localapi/v0/status?peers=false", null)
        val body = (response.bodyBytes() ?: ByteArray(0)).decodeToString()
        // An answer without a state still proves the engine is alive; treat it as starting.
        result.complete(TunnelHealth.backendStateFromStatusJson(body) ?: "NoState")
      } catch (e: Exception) {
        TSLog.w(TAG, "Engine did not answer: $e")
        result.complete(null)
      } finally {
        probeInFlight.set(false)
      }
    }
    val state = withTimeoutOrNull(PROBE_TIMEOUT_MILLIS + 2_000L) { result.await() }
    return TunnelHealth.engineFromBackendState(state)
  }

  private fun interfaceUp(): Boolean =
      try {
        App.get().getAppScopedViewModel().vpnActive.value
      } catch (e: Exception) {
        // Cannot tell, so do not treat it as a fault.
        true
      }

  private fun armDeadMan(context: Context) {
    setAlarm(context, REQUEST_DEAD_MAN, DEAD_MAN_MILLIS, "process was not running")
  }

  private fun alarmIntent(context: Context, requestCode: Int, reason: String?): PendingIntent =
      PendingIntent.getBroadcast(
          context,
          requestCode,
          Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_CHECK
            reason?.let { putExtra(EXTRA_REASON, it) }
          },
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

  private fun setAlarm(context: Context, requestCode: Int, delayMillis: Long, reason: String) {
    try {
      val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
      val at = SystemClock.elapsedRealtime() + delayMillis
      val intent = alarmIntent(context, requestCode, reason)
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, ALARM_WINDOW_MILLIS, intent)
      } else {
        // From Android 12 a window is at least ten minutes, which is no use here.
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
      }
    } catch (e: Exception) {
      TSLog.w(TAG, "Failed to set alarm: $e")
    }
  }

  private fun cancelAlarm(context: Context, requestCode: Int) {
    try {
      val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
      alarms.cancel(alarmIntent(context, requestCode, null))
    } catch (e: Exception) {
      TSLog.w(TAG, "Failed to cancel alarm: $e")
    }
  }

  /**
   * Receives the alarms. By the time this runs the process is alive again and [App] has restarted
   * the monitor, so all that is left is to bring the tunnel back if it is missing.
   */
  class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
      if (intent?.action != ACTION_CHECK) return
      sync(context)
      if (
          AlwaysOnWatchdogWorker.shouldReconnect(
              keepConnected = AlwaysOn.keepConnected(context),
              userDisconnected = AlwaysOn.userDisconnected(context),
              tunnelRequested = IPNService.tunnelRequested,
          )
      ) {
        AlwaysOn.reconnect(context, intent.getStringExtra(EXTRA_REASON) ?: "alarm")
      }
    }
  }
}

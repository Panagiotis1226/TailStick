// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import android.content.Context
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Build
import androidx.core.content.edit
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.tailscale.ipn.ui.util.AndroidTVUtil
import com.tailscale.ipn.util.TSLog
import java.util.concurrent.TimeUnit

/**
 * AlwaysOn holds the app-level "stay connected" behaviour that does not depend on the system's
 * always-on VPN setting (which Fire OS hides): start on boot, a monitor and a periodic watchdog
 * that bring the tunnel back if it died or stopped working, and an optional keep-awake lock for
 * devices that route traffic for others.
 *
 * Everything here reads plain SharedPreferences, so it is safe to call before the Go backend has
 * been initialized (for example from a boot receiver).
 */
object AlwaysOn {
  private const val TAG = "AlwaysOn"
  private const val PREFS = "always_on"
  private const val KEY_START_ON_BOOT = "startOnBoot"
  private const val KEY_KEEP_CONNECTED = "keepConnected"
  private const val KEY_KEEP_AWAKE = "keepAwake"
  private const val KEY_USER_DISCONNECTED = "userDisconnected"

  private const val WATCHDOG_WORK = "always-on-watchdog"
  private const val RECONNECT_WORK = "always-on-reconnect"
  // 15 minutes is the shortest period WorkManager allows.
  private const val WATCHDOG_PERIOD_MINUTES = 15L

  private fun prefs(context: Context): SharedPreferences =
      context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun startOnBoot(context: Context): Boolean = prefs(context).getBoolean(KEY_START_ON_BOOT, true)

  fun setStartOnBoot(context: Context, value: Boolean) {
    prefs(context).edit { putBoolean(KEY_START_ON_BOOT, value) }
  }

  fun keepConnected(context: Context): Boolean = prefs(context).getBoolean(KEY_KEEP_CONNECTED, true)

  fun setKeepConnected(context: Context, value: Boolean) {
    prefs(context).edit { putBoolean(KEY_KEEP_CONNECTED, value) }
    syncWatchdog(context)
  }

  /**
   * Whether to hold a CPU and Wi-Fi lock while this device routes traffic for others. Defaults to
   * on for TV devices, which are mains powered and are the ones likely to act as an exit node or
   * subnet router, and off elsewhere because it costs battery.
   */
  fun keepAwake(context: Context): Boolean =
      prefs(context).getBoolean(KEY_KEEP_AWAKE, AndroidTVUtil.isAndroidTV())

  fun setKeepAwake(context: Context, value: Boolean) {
    prefs(context).edit { putBoolean(KEY_KEEP_AWAKE, value) }
    IPNService.current?.syncKeepAwake()
  }

  /**
   * Whether the keep-awake locks should be held right now. They only earn their cost while other
   * devices depend on this one to forward packets, which is when it advertises routes (an exit node
   * advertises the default routes). A device that is only a client can sleep normally: the system
   * wakes it for its own traffic.
   */
  fun shouldHoldKeepAwake(
      keepAwake: Boolean,
      tunnelRequested: Boolean,
      advertisedRoutes: List<String>?,
  ): Boolean = keepAwake && tunnelRequested && !advertisedRoutes.isNullOrEmpty()

  /**
   * True after the user disconnected on purpose. The watchdog leaves the tunnel alone until the
   * user connects again or the device reboots, so "keep connected" never fights a manual
   * disconnect.
   */
  fun userDisconnected(context: Context): Boolean =
      prefs(context).getBoolean(KEY_USER_DISCONNECTED, false)

  fun setUserDisconnected(context: Context, value: Boolean) {
    if (userDisconnected(context) == value) return
    prefs(context).edit { putBoolean(KEY_USER_DISCONNECTED, value) }
  }

  /**
   * Whether the tunnel can be started without any user interaction: the node is logged in and
   * authorized, and this app still holds the VPN consent.
   */
  fun canStartUnattended(context: Context): Boolean {
    if (!UninitializedApp.get().isAbleToStartVPN()) return false
    return try {
      VpnService.prepare(context.applicationContext) == null
    } catch (e: Exception) {
      TSLog.w(TAG, "VpnService.prepare failed: $e")
      false
    }
  }

  /**
   * Starts the tunnel directly. Only call this from a context that is allowed to start a foreground
   * service (a boot or package-replaced broadcast, or the foreground).
   *
   * @return true if a start was requested.
   */
  fun startNow(context: Context, reason: String): Boolean {
    if (!canStartUnattended(context)) {
      TSLog.d(TAG, "Not starting ($reason): not logged in or VPN consent missing")
      return false
    }
    TSLog.d(TAG, "Starting VPN ($reason)")
    UninitializedApp.get().startVPN()
    return true
  }

  /**
   * Asks for the tunnel to be started from the background. This goes through the same expedited
   * worker that the CONNECT_VPN broadcast uses, because on Android 12+ a plain background start of
   * a foreground service can be refused.
   */
  fun requestReconnect(context: Context, reason: String) {
    if (!canStartUnattended(context)) {
      TSLog.d(TAG, "Not reconnecting ($reason): not logged in or VPN consent missing")
      return
    }
    TSLog.d(TAG, "Requesting reconnect ($reason)")
    val request =
        OneTimeWorkRequest.Builder(StartVPNWorker::class.java)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
    WorkManager.getInstance(context.applicationContext)
        .enqueueUniqueWork(RECONNECT_WORK, ExistingWorkPolicy.KEEP, request)
  }

  /**
   * Brings the tunnel up from wherever the caller happens to be running. Up to Android 11, which
   * covers every Fire OS release, a foreground service can be started directly from the background,
   * and that is the fastest way. Later versions refuse that, so go through the expedited worker.
   */
  fun reconnect(context: Context, reason: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
      startNow(context, reason)
    } else {
      requestReconnect(context, reason)
    }
  }

  /** Starts or stops the monitor and the watchdog to match the "keep connected" setting. */
  fun syncWatchdog(context: Context) {
    TunnelMonitor.sync(context)
    val workManager = WorkManager.getInstance(context.applicationContext)
    if (keepConnected(context)) {
      val request =
          PeriodicWorkRequest.Builder(
                  AlwaysOnWatchdogWorker::class.java,
                  WATCHDOG_PERIOD_MINUTES,
                  TimeUnit.MINUTES,
              )
              .build()
      workManager.enqueueUniquePeriodicWork(
          WATCHDOG_WORK,
          ExistingPeriodicWorkPolicy.KEEP,
          request,
      )
    } else {
      workManager.cancelUniqueWork(WATCHDOG_WORK)
    }
  }
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * Periodic check that brings the tunnel back when it should be up but is not, for example after the
 * system killed the process under memory pressure and did not restart the service.
 *
 * It deliberately does nothing while the tunnel service is alive, and never overrides a manual
 * disconnect.
 */
class AlwaysOnWatchdogWorker(appContext: Context, workerParams: WorkerParameters) :
    Worker(appContext, workerParams) {

  override fun doWork(): Result {
    val context = applicationContext
    if (
        shouldReconnect(
            keepConnected = AlwaysOn.keepConnected(context),
            userDisconnected = AlwaysOn.userDisconnected(context),
            tunnelRequested = IPNService.tunnelRequested,
        )
    ) {
      AlwaysOn.requestReconnect(context, "watchdog")
    }
    return Result.success()
  }

  companion object {
    /** The watchdog's decision, kept free of Android types so it can be unit tested. */
    fun shouldReconnect(
        keepConnected: Boolean,
        userDisconnected: Boolean,
        tunnelRequested: Boolean,
    ): Boolean = keepConnected && !userDisconnected && !tunnelRequested
  }
}

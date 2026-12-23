// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the tunnel up after the device boots or after the app is updated, without the user having
 * to open the app. This is what makes the node usable as an unattended exit node or subnet router
 * on devices where the system's always-on VPN setting is not reachable.
 *
 * Boot and package-replaced broadcasts are exempt from the Android 12+ limits on starting a
 * foreground service from the background, so the service can be started directly from here.
 */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    when (intent?.action) {
      Intent.ACTION_BOOT_COMPLETED,
      ACTION_QUICKBOOT_POWERON -> {
        AlwaysOn.syncWatchdog(context)
        if (AlwaysOn.startOnBoot(context)) {
          // A reboot clears an earlier manual disconnect: "start on boot" means what it says.
          AlwaysOn.setUserDisconnected(context, false)
          AlwaysOn.startNow(context, "boot")
        }
      }
      Intent.ACTION_MY_PACKAGE_REPLACED -> {
        // Updating the app kills the running tunnel. Restore it unless the user had turned it off.
        AlwaysOn.syncWatchdog(context)
        if (AlwaysOn.keepConnected(context) && !AlwaysOn.userDisconnected(context)) {
          AlwaysOn.startNow(context, "app updated")
        }
      }
    }
  }

  companion object {
    // Sent instead of BOOT_COMPLETED by some vendor "fast boot" implementations.
    private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
  }
}

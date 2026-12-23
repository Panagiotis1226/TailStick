// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.util.Log
import kotlin.concurrent.thread
import libtailscale.Libtailscale

/**
 * Hands the engine's unused memory back to the system when Android says the device is running low.
 *
 * The Go engine holds on to memory it has freed for a while, in case it needs it again. On a stick
 * with 1 GB of RAM that is the wrong trade: when Android runs short it starts killing processes,
 * and a restart costs far more than one garbage collection. Android reports the shortage first,
 * through [ComponentCallbacks2.onTrimMemory], so this listens for it.
 */
object MemoryPressure : ComponentCallbacks2 {
  private const val TAG = "MemoryPressure"

  fun register(app: Application) {
    app.registerComponentCallbacks(this)
  }

  /**
   * Whether a trim level means the system is genuinely short of memory. The remaining levels only
   * say that the app's UI went out of view or that things are slightly tight, which is not worth a
   * forced garbage collection.
   */
  fun isUnderPressure(level: Int): Boolean =
      level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
          level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
          level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

  override fun onTrimMemory(level: Int) {
    if (isUnderPressure(level)) trim("trim level $level")
  }

  @Deprecated("Deprecated in the platform; still delivered on the Android versions Fire OS uses")
  override fun onLowMemory() = trim("low memory")

  override fun onConfigurationChanged(newConfig: Configuration) {}

  private fun trim(reason: String) {
    // Off the main thread: this runs a full garbage collection in the engine.
    thread(name = "tailstick-trim", isDaemon = true) {
      try {
        if (Libtailscale.trimMemory()) Log.i(TAG, "Returned unused engine memory ($reason)")
      } catch (e: Throwable) {
        Log.w(TAG, "Could not trim engine memory: $e")
      }
    }
  }
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlwaysOnWatchdogWorkerTest {
  private fun decide(keepConnected: Boolean, userDisconnected: Boolean, tunnelRequested: Boolean) =
      AlwaysOnWatchdogWorker.shouldReconnect(keepConnected, userDisconnected, tunnelRequested)

  @Test
  fun reconnectsWhenTunnelDiedUnexpectedly() {
    assertTrue(decide(keepConnected = true, userDisconnected = false, tunnelRequested = false))
  }

  @Test
  fun leavesARunningTunnelAlone() {
    assertFalse(decide(keepConnected = true, userDisconnected = false, tunnelRequested = true))
  }

  @Test
  fun respectsAManualDisconnect() {
    assertFalse(decide(keepConnected = true, userDisconnected = true, tunnelRequested = false))
  }

  @Test
  fun doesNothingWhenKeepConnectedIsOff() {
    assertFalse(decide(keepConnected = false, userDisconnected = false, tunnelRequested = false))
    assertFalse(decide(keepConnected = false, userDisconnected = true, tunnelRequested = false))
    assertFalse(decide(keepConnected = false, userDisconnected = false, tunnelRequested = true))
  }
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlwaysOnKeepAwakeTest {
  private val exitNodeRoutes = listOf("0.0.0.0/0", "::/0")
  private val subnetRoutes = listOf("192.168.1.0/24")

  @Test
  fun heldWhileAdvertisingAnExitNode() {
    assertTrue(AlwaysOn.shouldHoldKeepAwake(true, true, exitNodeRoutes))
  }

  @Test
  fun heldWhileAdvertisingSubnetRoutes() {
    assertTrue(AlwaysOn.shouldHoldKeepAwake(true, true, subnetRoutes))
  }

  @Test
  fun notHeldWhenOnlyAClient() {
    assertFalse(AlwaysOn.shouldHoldKeepAwake(true, true, emptyList()))
    assertFalse(AlwaysOn.shouldHoldKeepAwake(true, true, null))
  }

  @Test
  fun notHeldWhenTheTunnelIsDown() {
    assertFalse(AlwaysOn.shouldHoldKeepAwake(true, false, exitNodeRoutes))
  }

  @Test
  fun notHeldWhenTheSettingIsOff() {
    assertFalse(AlwaysOn.shouldHoldKeepAwake(false, true, exitNodeRoutes))
  }
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

import com.tailscale.ipn.TunnelHealth.Action
import com.tailscale.ipn.TunnelHealth.Engine
import com.tailscale.ipn.TunnelHealth.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelHealthTest {
  private fun observe(
      keepConnected: Boolean = true,
      userDisconnected: Boolean = false,
      canStartUnattended: Boolean = true,
      serviceRequested: Boolean = true,
      engine: Engine? = Engine.Running,
      interfaceUp: Boolean = true,
      online: Boolean = true,
  ) =
      TunnelHealth.verdict(
          TunnelHealth.Observation(
              keepConnected,
              userDisconnected,
              canStartUnattended,
              serviceRequested,
              engine,
              interfaceUp,
              online,
          )
      )

  /**
   * Feeds the same verdict [times] times and returns the checks (from 1) that produced an action.
   */
  private fun actionsAt(tracker: TunnelHealth.Tracker, verdict: Verdict, times: Int) =
      (1..times).mapNotNull { i ->
        tracker.next(verdict).takeIf { it != Action.None }?.let { i to it }
      }

  @Test
  fun aRunningEngineWithAnInterfaceIsHealthy() {
    assertEquals(Verdict.Healthy, observe())
  }

  @Test
  fun aLiveServiceIsNotEnough() {
    assertEquals(Verdict.EngineStopped, observe(engine = Engine.Stopped))
    assertEquals(Verdict.EngineStarting, observe(engine = Engine.Starting))
    assertEquals(Verdict.EngineUnresponsive, observe(engine = Engine.Unresponsive))
    assertEquals(Verdict.EngineUnresponsive, observe(engine = null))
    assertEquals(Verdict.InterfaceDown, observe(interfaceUp = false))
  }

  @Test
  fun leavesTheTunnelAloneWhenNotWanted() {
    assertEquals(Verdict.Idle, observe(keepConnected = false, engine = Engine.Stopped))
    assertEquals(Verdict.Idle, observe(userDisconnected = true, serviceRequested = false))
  }

  @Test
  fun aMissingServiceIsRepairedOnlyIfThatCanWorkUnattended() {
    assertEquals(Verdict.ServiceDown, observe(serviceRequested = false, engine = null))
    assertEquals(
        Verdict.NeedsUser,
        observe(serviceRequested = false, engine = null, canStartUnattended = false),
    )
  }

  @Test
  fun aLoggedOutEngineNeedsTheUser() {
    assertEquals(Verdict.NeedsUser, observe(engine = Engine.NeedsUser))
  }

  @Test
  fun startingWithoutANetworkIsNotAFault() {
    assertEquals(Verdict.Offline, observe(engine = Engine.Starting, online = false))
  }

  @Test
  fun mapsBackendStates() {
    assertEquals(Engine.Running, TunnelHealth.engineFromBackendState("Running"))
    assertEquals(Engine.Stopped, TunnelHealth.engineFromBackendState("Stopped"))
    assertEquals(Engine.Starting, TunnelHealth.engineFromBackendState("Starting"))
    assertEquals(Engine.Starting, TunnelHealth.engineFromBackendState("NoState"))
    assertEquals(Engine.Starting, TunnelHealth.engineFromBackendState("SomethingNew"))
    assertEquals(Engine.NeedsUser, TunnelHealth.engineFromBackendState("NeedsLogin"))
    assertEquals(Engine.NeedsUser, TunnelHealth.engineFromBackendState("NeedsMachineAuth"))
    assertEquals(Engine.NeedsUser, TunnelHealth.engineFromBackendState("InUseOtherUser"))
    assertEquals(Engine.Unresponsive, TunnelHealth.engineFromBackendState(null))
  }

  @Test
  fun readsTheStateFromAStatusReply() {
    val body = """{"Version":"1.106.8","TUN":true,"BackendState":"Running","AuthURL":""}"""
    assertEquals("Running", TunnelHealth.backendStateFromStatusJson(body))
    assertEquals(
        "Stopped",
        TunnelHealth.backendStateFromStatusJson("{\n \"BackendState\": \"Stopped\"\n}"),
    )
    assertNull(TunnelHealth.backendStateFromStatusJson("""{"error":"nope"}"""))
    assertNull(TunnelHealth.backendStateFromStatusJson(""))
  }

  @Test
  fun neverActsOnAHealthyOrUnfixableTunnel() {
    for (verdict in listOf(Verdict.Healthy, Verdict.Idle, Verdict.NeedsUser, Verdict.Offline)) {
      assertTrue(actionsAt(TunnelHealth.Tracker(), verdict, 200).isEmpty())
    }
  }

  @Test
  fun aMissingServiceIsBroughtBackAtOnce() {
    assertEquals(Action.Reconnect, TunnelHealth.Tracker().next(Verdict.ServiceDown))
  }

  @Test
  fun aProblemMustPersistBeforeItIsActedOn() {
    assertEquals(
        listOf(2 to Action.Reconnect),
        actionsAt(TunnelHealth.Tracker(), Verdict.EngineStopped, 3),
    )
    assertEquals(
        listOf(3 to Action.RestartProcess),
        actionsAt(TunnelHealth.Tracker(), Verdict.EngineUnresponsive, 5),
    )
    assertEquals(
        listOf(4 to Action.RestartTunnel),
        actionsAt(TunnelHealth.Tracker(), Verdict.InterfaceDown, 7),
    )
    assertEquals(
        listOf(6 to Action.RestartTunnel),
        actionsAt(TunnelHealth.Tracker(), Verdict.EngineStarting, 11),
    )
  }

  @Test
  fun aBlipDoesNotCount() {
    val tracker = TunnelHealth.Tracker()
    repeat(5) { assertEquals(Action.None, tracker.next(Verdict.EngineStarting)) }
    assertEquals(Action.None, tracker.next(Verdict.Healthy))
    // The count starts again.
    assertEquals(listOf(6 to Action.RestartTunnel), actionsAt(tracker, Verdict.EngineStarting, 6))
  }

  @Test
  fun repairsThatDoNotHelpAreSpacedFurtherApart() {
    // Waits of 6, 12, 24, 48 and then 96 checks, where the doubling stops.
    assertEquals(
        listOf(6, 18, 42, 90, 186, 282),
        actionsAt(TunnelHealth.Tracker(), Verdict.EngineStarting, 300).map { it.first },
    )
  }

  @Test
  fun recoveryResetsTheSpacing() {
    val tracker = TunnelHealth.Tracker()
    actionsAt(tracker, Verdict.EngineStarting, 90)
    tracker.next(Verdict.Healthy)
    assertEquals(listOf(6 to Action.RestartTunnel), actionsAt(tracker, Verdict.EngineStarting, 6))
  }

  @Test
  fun aRepairThatChangesTheSymptomStillCountsAsFailed() {
    val tracker = TunnelHealth.Tracker()
    // The service is restarted, comes up, but the engine then sits in Starting.
    assertEquals(Action.Reconnect, tracker.next(Verdict.ServiceDown))
    // One failed repair so far, so Starting waits 12 checks rather than 6.
    assertEquals(listOf(12 to Action.RestartTunnel), actionsAt(tracker, Verdict.EngineStarting, 12))
  }

  @Test
  fun processRestartsAreRare() {
    val halfHour = 30 * 60 * 1000L
    assertTrue(TunnelMonitor.processRestartAllowed(nowMillis = 1_000_000L, lastMillis = 0L))
    assertFalse(TunnelMonitor.processRestartAllowed(nowMillis = halfHour, lastMillis = 1L))
    assertTrue(TunnelMonitor.processRestartAllowed(nowMillis = halfHour + 1, lastMillis = 1L))
    // The clock was set back: do not lock the repair out until it catches up.
    assertTrue(TunnelMonitor.processRestartAllowed(nowMillis = 5L, lastMillis = 1_000_000L))
  }
}

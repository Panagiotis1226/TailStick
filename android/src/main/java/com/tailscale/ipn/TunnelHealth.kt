// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn

/**
 * TunnelHealth decides whether the tunnel is really working and what to do when it is not. A
 * running service is not proof of a working tunnel: the engine behind it can be stopped, stuck
 * while starting, running without a VPN interface, or not answering at all.
 *
 * Everything here is free of Android types so it can be unit tested. [TunnelMonitor] gathers the
 * observations and carries out the actions.
 */
object TunnelHealth {
  /** What the engine said about itself when asked. */
  enum class Engine {
    /** No answer within the time limit. */
    Unresponsive,
    /** Logged out, key expired, or waiting for an admin to approve the device. */
    NeedsUser,
    Stopped,
    Starting,
    Running,
  }

  data class Observation(
      val keepConnected: Boolean,
      val userDisconnected: Boolean,
      /** The device is logged in and this app still holds the VPN consent. */
      val canStartUnattended: Boolean,
      /** A service instance in this process has been asked to bring the tunnel up. */
      val serviceRequested: Boolean,
      /** Null when the engine was not asked because no service is up. */
      val engine: Engine?,
      /** The engine reported that the VPN interface is established. */
      val interfaceUp: Boolean,
      /** The device has a network to reach the internet through. */
      val online: Boolean,
  )

  enum class Verdict {
    /** Not this code's business: "keep connected" is off or the user disconnected on purpose. */
    Idle,
    Healthy,
    /** Only the user can fix it: log in, approve the device, or grant the VPN consent again. */
    NeedsUser,
    /** No network, so there is nothing to repair. */
    Offline,
    ServiceDown,
    EngineStopped,
    EngineStarting,
    InterfaceDown,
    EngineUnresponsive,
  }

  enum class Action {
    None,
    /** Ask for the tunnel to be brought up. */
    Reconnect,
    /** Take the tunnel down and bring it up again. */
    RestartTunnel,
    /** Kill and restart the app's process: the only way out of an engine that does not answer. */
    RestartProcess,
  }

  fun verdict(o: Observation): Verdict {
    if (!o.keepConnected || o.userDisconnected) return Verdict.Idle
    if (!o.serviceRequested) {
      return if (o.canStartUnattended) Verdict.ServiceDown else Verdict.NeedsUser
    }
    return when (o.engine) {
      null,
      Engine.Unresponsive -> Verdict.EngineUnresponsive
      Engine.NeedsUser -> Verdict.NeedsUser
      Engine.Stopped -> Verdict.EngineStopped
      Engine.Starting -> if (o.online) Verdict.EngineStarting else Verdict.Offline
      Engine.Running -> if (o.interfaceUp) Verdict.Healthy else Verdict.InterfaceDown
    }
  }

  /** Maps the engine's BackendState to what matters here. Unknown values count as starting. */
  fun engineFromBackendState(state: String?): Engine =
      when (state) {
        null -> Engine.Unresponsive
        "Running" -> Engine.Running
        "Stopped" -> Engine.Stopped
        "NeedsLogin",
        "NeedsMachineAuth",
        "InUseOtherUser" -> Engine.NeedsUser
        else -> Engine.Starting
      }

  private val backendStatePattern = Regex("\"BackendState\"\\s*:\\s*\"([A-Za-z]+)\"")

  /** Pulls BackendState out of the engine's status reply, or null if it is not there. */
  fun backendStateFromStatusJson(body: String): String? =
      backendStatePattern.find(body)?.groupValues?.get(1)

  /** The repair for a verdict, and how many checks in a row must agree before it is tried. */
  private fun repairFor(verdict: Verdict): Pair<Action, Int>? =
      when (verdict) {
        // A missing service is unambiguous, so act on the first sighting.
        Verdict.ServiceDown -> Action.Reconnect to 1
        // The engine passes through Stopped during a restart; give it one check to move on.
        Verdict.EngineStopped -> Action.Reconnect to 2
        Verdict.InterfaceDown -> Action.RestartTunnel to 4
        // Starting can legitimately take a while on a slow link.
        Verdict.EngineStarting -> Action.RestartTunnel to 6
        Verdict.EngineUnresponsive -> Action.RestartProcess to 3
        Verdict.Idle,
        Verdict.Healthy,
        Verdict.NeedsUser,
        Verdict.Offline -> null
      }

  /**
   * Turns a series of verdicts into actions. A problem has to persist before it is acted on, and
   * each repair that does not help doubles the wait before the next one (up to 16 times), so a
   * problem that cannot be repaired from here, such as a control server that is down, does not
   * cause endless restarts.
   */
  class Tracker {
    private var last: Verdict = Verdict.Healthy
    private var streak = 0
    private var failedRepairs = 0

    @Synchronized
    fun next(verdict: Verdict): Action {
      if (verdict != last) {
        last = verdict
        streak = 0
      }
      val repair = repairFor(verdict)
      if (repair == null) {
        failedRepairs = 0
        return Action.None
      }
      streak++
      val (action, checks) = repair
      if (streak < checks shl minOf(failedRepairs, MAX_BACKOFF_DOUBLINGS)) return Action.None
      streak = 0
      failedRepairs++
      return action
    }
  }

  private const val MAX_BACKOFF_DOUBLINGS = 4
}

// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.tailscale.ipn.AlwaysOn
import com.tailscale.ipn.R
import com.tailscale.ipn.ui.components.Header
import com.tailscale.ipn.ui.components.ListItemSwitch
import com.tailscale.ipn.ui.components.ListItemText
import com.tailscale.ipn.ui.theme.AppTheme
import com.tailscale.ipn.ui.util.AndroidTVUtil
import com.tailscale.ipn.ui.util.Lists
import com.tailscale.ipn.util.TSLog

private const val TAG = "AlwaysOnView"

/** The adb commands that stand in for a system settings screen the device does not offer. */
internal object AlwaysOnAdb {
  fun batteryExemption(packageName: String): String =
      "adb shell dumpsys deviceidle whitelist +$packageName"

  fun systemAlwaysOnVpn(packageName: String): String =
      "adb shell settings put secure always_on_vpn_app $packageName\nadb reboot"
}

@Composable
fun AlwaysOnView(backToSettings: () -> Unit) {
  val context = LocalContext.current
  val packageName = context.packageName

  var startOnBoot by remember { mutableStateOf(AlwaysOn.startOnBoot(context)) }
  var keepConnected by remember { mutableStateOf(AlwaysOn.keepConnected(context)) }
  var keepAwake by remember { mutableStateOf(AlwaysOn.keepAwake(context)) }
  var batteryExempt by remember { mutableStateOf(isBatteryExempt(context)) }
  var adbCommand by remember { mutableStateOf<String?>(null) }

  // The exemption is granted on a system screen, so re-read it whenever we come back.
  LifecycleResumeEffect(Unit) {
    batteryExempt = isBatteryExempt(context)
    onPauseOrDispose {}
  }

  AlwaysOnScreen(
      state =
          AlwaysOnUIState(
              startOnBoot = startOnBoot,
              keepConnected = keepConnected,
              keepAwake = keepAwake,
              batteryExempt = batteryExempt,
          ),
      isTv = AndroidTVUtil.isAndroidTV(),
      onBack = backToSettings,
      onToggleStartOnBoot = {
        AlwaysOn.setStartOnBoot(context, it)
        startOnBoot = it
      },
      onToggleKeepConnected = {
        AlwaysOn.setKeepConnected(context, it)
        keepConnected = it
      },
      onToggleKeepAwake = {
        AlwaysOn.setKeepAwake(context, it)
        keepAwake = it
      },
      onBatteryClick = {
        if (!requestBatteryExemption(context)) {
          adbCommand = AlwaysOnAdb.batteryExemption(packageName)
        }
      },
      onSystemVpnClick = {
        if (!openVpnSettings(context)) {
          adbCommand = AlwaysOnAdb.systemAlwaysOnVpn(packageName)
        }
      },
  )

  adbCommand?.let { command ->
    AlertDialog(
        onDismissRequest = { adbCommand = null },
        title = { Text(stringResource(R.string.always_on_adb_title)) },
        text = {
          Column {
            Text(stringResource(R.string.always_on_adb_explanation))
            Text(
                command,
                modifier = Modifier.padding(top = 12.dp),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
          }
        },
        confirmButton = {
          TextButton(onClick = { adbCommand = null }) { Text(stringResource(R.string.ok)) }
        },
    )
  }
}

private data class AlwaysOnUIState(
    val startOnBoot: Boolean,
    val keepConnected: Boolean,
    val keepAwake: Boolean,
    val batteryExempt: Boolean,
)

@Composable
private fun AlwaysOnScreen(
    state: AlwaysOnUIState,
    isTv: Boolean,
    onBack: () -> Unit,
    onToggleStartOnBoot: (Boolean) -> Unit,
    onToggleKeepConnected: (Boolean) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onBatteryClick: () -> Unit,
    onSystemVpnClick: () -> Unit,
) {
  Scaffold(topBar = { Header(R.string.always_on, onBack = onBack, isTv = isTv) }) { innerPadding ->
    Column(modifier = Modifier.padding(innerPadding).verticalScroll(rememberScrollState())) {
      ListItemSwitch(
          R.string.always_on_start_on_boot,
          subtitle = stringResource(R.string.always_on_start_on_boot_subtitle),
          isOn = state.startOnBoot,
          onToggle = onToggleStartOnBoot,
      )

      Lists.ItemDivider()
      ListItemSwitch(
          R.string.always_on_keep_connected,
          subtitle = stringResource(R.string.always_on_keep_connected_subtitle),
          isOn = state.keepConnected,
          onToggle = onToggleKeepConnected,
      )

      Lists.ItemDivider()
      ListItemSwitch(
          R.string.always_on_keep_awake,
          subtitle = stringResource(R.string.always_on_keep_awake_subtitle),
          isOn = state.keepAwake,
          onToggle = onToggleKeepAwake,
      )

      Lists.SectionDivider()
      Lists.MutedHeader(text = stringResource(R.string.always_on_system_header))
      ListItemText(
          R.string.always_on_battery,
          subtitle =
              stringResource(
                  if (state.batteryExempt) R.string.always_on_battery_exempt
                  else R.string.always_on_battery_not_exempt
              ),
          onClick = onBatteryClick,
      )

      Lists.ItemDivider()
      ListItemText(
          R.string.always_on_system_vpn,
          subtitle = stringResource(R.string.always_on_system_vpn_subtitle),
          onClick = onSystemVpnClick,
      )

      Lists.SectionDivider()
      Lists.InfoItem(stringResource(R.string.always_on_adb_footer))
    }
  }
}

private fun isBatteryExempt(context: Context): Boolean =
    try {
      val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
      pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (e: Exception) {
      TSLog.w(TAG, "isIgnoringBatteryOptimizations failed: $e")
      false
    }

/**
 * Opens the system prompt that exempts this app from battery optimisation.
 *
 * @return false if the device has no such screen (common on TV devices).
 */
@SuppressLint("BatteryLife") // A VPN that routes for other devices is a sanctioned use of this.
private fun requestBatteryExemption(context: Context): Boolean {
  val intent =
      Intent(
          Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
          Uri.parse("package:${context.packageName}"),
      )
  return launch(context, intent)
}

/** @return false if the device has no VPN settings screen (common on Fire TV). */
private fun openVpnSettings(context: Context): Boolean =
    launch(context, Intent(Settings.ACTION_VPN_SETTINGS))

private fun launch(context: Context, intent: Intent): Boolean =
    try {
      context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    } catch (e: Exception) {
      TSLog.d(TAG, "No activity for ${intent.action}: $e")
      false
    }

@Preview(showSystemUi = true)
@Composable
private fun AlwaysOnPreview() {
  AppTheme {
    AlwaysOnScreen(
        state =
            AlwaysOnUIState(
                startOnBoot = true,
                keepConnected = true,
                keepAwake = true,
                batteryExempt = false,
            ),
        isTv = false,
        onBack = {},
        onToggleStartOnBoot = {},
        onToggleKeepConnected = {},
        onToggleKeepAwake = {},
        onBatteryClick = {},
        onSystemVpnClick = {},
    )
  }
}

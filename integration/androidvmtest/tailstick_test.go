// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package androidvmtest

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

// Checks of TailStick's always-on behaviour. They run after the smoke test has logged in and
// connected, on the same emulator.

const (
	monitorLogTag = "TunnelMonitor"
	// The monitor checks every 30 seconds; allow for a slow emulator.
	monitorVerdictWait = 3 * time.Minute
	// The emulator runs Android 13, which delivers the restart alarm up to a few minutes late and
	// does not restart the killed service by itself. Fire OS is based on older versions that keep
	// alarms to their window, so this limit says nothing about how long a Fire TV takes.
	recoveryWait = 8 * time.Minute
)

// monitorLog returns what the tunnel monitor has logged so far.
func monitorLog(e *androidEnv) string {
	out, _ := e.adb.runOutputAllowError("logcat", "-d", "-v", "time", "-s", monitorLogTag+":V", "AlwaysOn:V")
	return out
}

// checkMonitorSeesHealthyTunnel waits for the monitor to ask the engine for its state and conclude
// that the connected tunnel is healthy. A wrong conclusion here would make it restart a working
// tunnel, so also check that it has not tried to repair anything.
func checkMonitorSeesHealthyTunnel(t *testing.T, e *androidEnv) {
	t.Helper()
	deadline := time.Now().Add(monitorVerdictWait)
	var log string
	for time.Now().Before(deadline) {
		log = monitorLog(e)
		if strings.Contains(log, "Tunnel health: Healthy") {
			break
		}
		time.Sleep(5 * time.Second)
	}
	t.Logf("monitor log:\n%s", log)
	if !strings.Contains(log, "Tunnel health: Healthy") {
		t.Fatalf("the monitor did not report a healthy tunnel within %v", monitorVerdictWait)
	}
	for _, bad := range []string{"Restarting the tunnel", "Restarting the process", "Check failed"} {
		if strings.Contains(log, bad) {
			t.Fatalf("the monitor logged %q for a tunnel that works", bad)
		}
	}
}

func appPID(e *androidEnv) string {
	out, _ := e.adb.runOutputAllowError("shell", "pidof", androidPackage)
	return strings.TrimSpace(out)
}

// peerReachable runs the traffic probe once and reports whether the peer answered.
func (e *androidEnv) peerReachable(wait time.Duration) bool {
	const resultPath = "files/result"
	e.adb.runOutputAllowError("shell", "run-as", probePackage, "rm", "-f", resultPath)
	if _, err := e.adb.runOutputAllowError(
		"shell", "am", "broadcast",
		"-n", probeReceiver,
		"--es", "url", fmt.Sprintf("http://%s/", e.peerIP),
	); err != nil {
		return false
	}
	deadline := time.Now().Add(wait)
	for time.Now().Before(deadline) {
		got, err := e.adb.runOutputAllowError("shell", "run-as", probePackage, "cat", resultPath)
		if err == nil && got != "" {
			return strings.Contains(got, "exit=0\n") &&
				strings.Contains(got, "status=200\n") &&
				strings.Contains(got, "body="+wantBody+"\n")
		}
		time.Sleep(500 * time.Millisecond)
	}
	return false
}

// checkRecoversFromProcessKill kills the app's process the way the system does under memory
// pressure and waits for the tunnel to carry traffic again without anyone touching the device.
func checkRecoversFromProcessKill(t *testing.T, e *androidEnv) {
	t.Helper()
	oldPID := appPID(e)
	if oldPID == "" {
		t.Fatalf("%s is not running", androidPackage)
	}
	// Leave the app's screen first: the point is that nobody is looking.
	e.adb.run(t, "shell", "input", "keyevent", "KEYCODE_HOME")
	time.Sleep(2 * time.Second)

	// The auth key is used once, to add the device. A restarted app registers again with the key
	// the device already has, as it would with Headscale, so the test server must not demand the
	// auth key a second time.
	e.control.RequireAuthKey = ""

	killed := time.Now()
	e.adb.run(t, "shell", "su", "0", "kill", "-9", oldPID)

	deadline := killed.Add(recoveryWait)
	var newPID string
	for time.Now().Before(deadline) {
		if pid := appPID(e); pid != "" && pid != oldPID {
			newPID = pid
			break
		}
		time.Sleep(time.Second)
	}
	if newPID == "" {
		t.Logf("monitor log:\n%s", monitorLog(e))
		t.Fatalf("the app was not restarted within %v of being killed", recoveryWait)
	}
	t.Logf("process %s was killed; process %s started %v later", oldPID, newPID, time.Since(killed).Round(time.Second))

	for time.Now().Before(deadline) {
		if e.peerReachable(15 * time.Second) {
			t.Logf("the tunnel carried traffic again %v after the kill", time.Since(killed).Round(time.Second))
			t.Logf("monitor log:\n%s", monitorLog(e))
			return
		}
		time.Sleep(2 * time.Second)
	}
	t.Logf("monitor log:\n%s", monitorLog(e))
	t.Logf("engine log:\n%s", engineLog(e, newPID))
	t.Fatalf("the tunnel did not carry traffic again within %v of the process being killed", recoveryWait)
}

// engineLog returns what the restarted process logged about logging in and bringing the tunnel
// up, to show where a failed recovery stopped.
func engineLog(e *androidEnv, pid string) string {
	out, _ := e.adb.runOutputAllowError("logcat", "-d", "--pid="+pid)
	var kept []string
	for _, line := range strings.Split(out, "\n") {
		for _, want := range []string{
			"Switching ipn state", "RegisterReq", "authkey", "NeedsLogin", "doLogin",
			"Establish", "IPNService", "AlwaysOn", "TunnelMonitor", "VPN", "FATAL",
		} {
			if strings.Contains(line, want) {
				kept = append(kept, line)
				break
			}
		}
	}
	if len(kept) > 80 {
		kept = kept[len(kept)-80:]
	}
	return strings.Join(kept, "\n")
}

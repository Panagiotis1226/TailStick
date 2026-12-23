// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

// Package tailstickpgo holds the workload that TailStick's profile-guided optimisation profile is
// recorded from: two nodes on a private in-process tailnet pushing TCP through the tunnel. That
// exercises the same code a Fire TV runs as an exit node or subnet router: WireGuard encryption
// and decryption, the UDP transport, and the userspace network stack that forwards the traffic.
//
// It is a benchmark, so it never runs as part of the ordinary tests. `make firetv-pgo` runs it and
// writes libtailscale/tailstick.pgo.
package tailstickpgo

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"testing"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
	"tailscale.com/types/nettype"
)

const chunk = 256 << 10

// BenchmarkTunnel sends data from one node to the other and has it echoed back, so that both
// nodes encrypt and decrypt.
func BenchmarkTunnel(b *testing.B) {
	derpMap := runDERPAndSTUN(b)
	control := &testcontrol.Server{
		Logf:      logger.Discard,
		DERPMap:   derpMap,
		AllOnline: true,
	}
	controlServer := httptest.NewServer(control)
	b.Cleanup(controlServer.Close)

	server, serverIP := startNode(b, controlServer.URL, "server")
	client, _ := startNode(b, controlServer.URL, "client")

	ln, err := server.Listen("tcp", ":80")
	if err != nil {
		b.Fatal(err)
	}
	b.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				io.Copy(c, c)
			}()
		}
	}()

	waitForDirectPath(b, client, serverIP)

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	conn, err := client.Dial(ctx, "tcp", netip.AddrPortFrom(serverIP, 80).String())
	if err != nil {
		b.Fatal(err)
	}
	defer conn.Close()

	out := make([]byte, chunk)
	in := make([]byte, chunk)
	roundTrip := func() {
		done := make(chan error, 1)
		go func() {
			_, err := io.ReadFull(conn, in)
			done <- err
		}()
		if _, err := conn.Write(out); err != nil {
			b.Fatal(err)
		}
		if err := <-done; err != nil {
			b.Fatal(err)
		}
	}
	// Let TCP's window open before measuring.
	for range 32 {
		roundTrip()
	}

	b.SetBytes(2 * chunk)
	b.ResetTimer()
	for range b.N {
		roundTrip()
	}
	b.StopTimer()
}

func startNode(b *testing.B, controlURL, name string) (*tsnet.Server, netip.Addr) {
	b.Helper()
	s := &tsnet.Server{
		Dir:        b.TempDir(),
		ControlURL: controlURL,
		Hostname:   name,
		Ephemeral:  true,
		Logf:       logger.Discard,
		Store:      new(mem.Store),
	}
	b.Cleanup(func() { s.Close() })
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	status, err := s.Up(ctx)
	if err != nil {
		b.Fatalf("%s: Up: %v", name, err)
	}
	if len(status.TailscaleIPs) == 0 {
		b.Fatalf("%s: no Tailscale IPs", name)
	}
	return s, status.TailscaleIPs[0]
}

// waitForDirectPath waits until the nodes talk to each other directly. Until then traffic goes
// through the relay, which a profile of the tunnel should not be measuring.
func waitForDirectPath(b *testing.B, from *tsnet.Server, to netip.Addr) {
	b.Helper()
	lc, err := from.LocalClient()
	if err != nil {
		b.Fatal(err)
	}
	deadline := time.Now().Add(60 * time.Second)
	for time.Now().Before(deadline) {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		res, err := lc.Ping(ctx, to, tailcfg.PingDisco)
		cancel()
		if err == nil && res.Err == "" && res.Endpoint != "" {
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	b.Fatal("no direct path between the nodes")
}

func runDERPAndSTUN(b *testing.B) *tailcfg.DERPMap {
	b.Helper()

	d := derpserver.New(key.NewNode(), logger.Discard)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		b.Fatal(err)
	}
	httpsrv := httptest.NewUnstartedServer(derpserver.Handler(d))
	if err := httpsrv.Listener.Close(); err != nil {
		b.Fatal(err)
	}
	httpsrv.Listener = ln
	httpsrv.Config.TLSNextProto = make(map[string]func(*http.Server, *tls.Conn, http.Handler))
	httpsrv.StartTLS()

	stunAddr, stunCleanup := stuntest.ServeWithPacketListener(b, nettype.Std{})
	b.Cleanup(func() {
		httpsrv.CloseClientConnections()
		httpsrv.Close()
		d.Close()
		stunCleanup()
	})

	return &tailcfg.DERPMap{
		Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{
			1: {
				RegionID:   1,
				RegionCode: "test",
				Nodes: []*tailcfg.DERPNode{{
					Name:             "t1",
					RegionID:         1,
					HostName:         "127.0.0.1",
					IPv4:             "127.0.0.1",
					IPv6:             "none",
					STUNPort:         stunAddr.Port,
					DERPPort:         ln.Addr().(*net.TCPAddr).Port,
					InsecureForTests: true,
					STUNTestIP:       "127.0.0.1",
				}},
			},
		},
	}
}

package main

import (
	"context"
	"net"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
)

var hostOverrides = map[string][]net.IP{}

// DNS 缓存：避免每次请求都重新解析导致落到不稳定 IP。
type dnsEntry struct {
	ips      []net.IP
	resolved time.Time
	failures map[string]int // ip -> 连续失败次数
	lastGood string
}

var (
	dnsMu    sync.RWMutex
	dnsCache = map[string]*dnsEntry{}
	dnsTTL   = 30 * time.Minute
)

// loadHostOverrides 读取 App 通过 Java 的 InetAddress 解析后传入的 DOUBAO_HOSTS。
// 格式：host=ip1,ip2;host2=ip1
func loadHostOverrides() {
	raw := strings.TrimSpace(os.Getenv("DOUBAO_HOSTS"))
	if raw == "" {
		return
	}
	for _, item := range strings.Split(raw, ";") {
		item = strings.TrimSpace(item)
		if item == "" {
			continue
		}
		kv := strings.SplitN(item, "=", 2)
		if len(kv) != 2 {
			continue
		}
		host := strings.ToLower(strings.TrimSpace(kv[0]))
		for _, s := range strings.Split(kv[1], ",") {
			ip := net.ParseIP(strings.TrimSpace(s))
			if ip != nil {
				hostOverrides[host] = append(hostOverrides[host], ip)
			}
		}
	}
}

func lookupPublicDNS(ctx context.Context, host string) []net.IP {
	servers := []string{"223.5.5.5:53", "119.29.29.29:53", "114.114.114.114:53", "8.8.8.8:53"}
	for _, srv := range servers {
		srv := srv
		r := &net.Resolver{
			PreferGo: true,
			Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
				d := &net.Dialer{Timeout: 4 * time.Second}
				return d.DialContext(ctx, "udp", srv)
			},
		}
		cctx, cancel := context.WithTimeout(ctx, 6*time.Second)
		addrs, err := r.LookupIPAddr(cctx, host)
		cancel()
		if err == nil && len(addrs) > 0 {
			out := make([]net.IP, 0, len(addrs))
			for _, a := range addrs {
				out = append(out, a.IP)
			}
			return out
		}
		if ctx.Err() != nil {
			return nil
		}
	}
	return nil
}

// resolveCached 返回带缓存的 IP 列表：优先 App 传入、再用缓存、最后公网 DNS。
func resolveCached(ctx context.Context, host string) []net.IP {
	host = strings.ToLower(host)
	if ov := hostOverrides[host]; len(ov) > 0 {
		return ov
	}
	now := time.Now()
	dnsMu.RLock()
	e := dnsCache[host]
	if e != nil && now.Sub(e.resolved) < dnsTTL && len(e.ips) > 0 {
		ips := append([]net.IP(nil), e.ips...)
		dnsMu.RUnlock()
		return ips
	}
	dnsMu.RUnlock()

	ips := lookupPublicDNS(ctx, host)
	if len(ips) == 0 {
		// 解析失败但旧缓存还在：继续用旧的，比直接断线强
		dnsMu.RLock()
		e = dnsCache[host]
		if e != nil && len(e.ips) > 0 {
			ips = append([]net.IP(nil), e.ips...)
		}
		dnsMu.RUnlock()
		return ips
	}
	dnsMu.Lock()
	dnsCache[host] = &dnsEntry{
		ips:      ips,
		resolved: now,
		failures: map[string]int{},
	}
	dnsMu.Unlock()
	return ips
}

// reportDialResult 记录某个 IP 的连通结果，用于排序时把失败多的 IP 排后面。
func reportDialResult(host, ip string, ok bool) {
	dnsMu.Lock()
	defer dnsMu.Unlock()
	e := dnsCache[strings.ToLower(host)]
	if e == nil {
		e = &dnsEntry{failures: map[string]int{}}
		dnsCache[strings.ToLower(host)] = e
	}
	if e.failures == nil {
		e.failures = map[string]int{}
	}
	if ok {
		e.failures[ip] = 0
		e.lastGood = ip
	} else {
		e.failures[ip]++
	}
}

func dialWithFallback(ctx context.Context, network, addr string) (net.Conn, error) {
	d := &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return d.DialContext(ctx, network, addr)
	}
	if ip := net.ParseIP(host); ip != nil {
		return d.DialContext(ctx, network, addr)
	}
	ips := resolveCached(ctx, host)
	if len(ips) == 0 {
		return d.DialContext(ctx, network, addr)
	}

	// 排序：IPv4 优先；上次成功的 IP 优先；失败次数少的优先。
	dnsMu.RLock()
	e := dnsCache[strings.ToLower(host)]
	lastGood := ""
	fails := map[string]int{}
	if e != nil {
		lastGood = e.lastGood
		for k, v := range e.failures {
			fails[k] = v
		}
	}
	dnsMu.RUnlock()
	sort.SliceStable(ips, func(i, j int) bool {
		i4, j4 := ips[i].To4() != nil, ips[j].To4() != nil
		if i4 != j4 {
			return i4
		}
		if (ips[i].String() == lastGood) != (ips[j].String() == lastGood) {
			return ips[i].String() == lastGood
		}
		return fails[ips[i].String()] < fails[ips[j].String()]
	})

	var lastErr error
	for _, ip := range ips {
		conn, derr := d.DialContext(ctx, network, net.JoinHostPort(ip.String(), port))
		if derr == nil {
			reportDialResult(host, ip.String(), true)
			return conn, nil
		}
		lastErr = derr
		reportDialResult(host, ip.String(), false)
		if ctx.Err() != nil {
			break
		}
	}
	if lastErr == nil {
		lastErr = &net.OpError{Op: "dial", Net: network, Err: err}
	}
	return nil, lastErr
}

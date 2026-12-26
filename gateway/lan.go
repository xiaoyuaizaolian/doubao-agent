package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

var (
	lanMu  sync.Mutex
	lanSrv *http.Server
)

func currentLANListen() string {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	if cfg == nil || strings.TrimSpace(cfg.LANListen) == "" {
		return "0.0.0.0:7866"
	}
	return cfg.LANListen
}

func localIPv4s() []string {
	out := make([]string, 0)
	addrs, err := net.InterfaceAddrs()
	if err != nil {
		return out
	}
	for _, a := range addrs {
		ipNet, ok := a.(*net.IPNet)
		if !ok || ipNet.IP == nil {
			continue
		}
		ip := ipNet.IP.To4()
		if ip == nil || ip.IsLoopback() {
			continue
		}
		out = append(out, ip.String())
	}
	return out
}

func startLANLocked() error {
	if lanSrv != nil {
		return nil
	}
	addr := currentLANListen()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := &http.Server{
		Addr:              addr,
		Handler:           withCORS(buildMux()),
		ReadHeaderTimeout: 15 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	lanSrv = srv
	go func() {
		_ = srv.Serve(ln)
	}()
	return nil
}

func stopLANLocked() {
	if lanSrv != nil {
		_ = lanSrv.Close()
		lanSrv = nil
	}
}

func lanStatus() map[string]any {
	cfgMu.Lock()
	enabled := cfg != nil && cfg.LANEnabled
	cfgMu.Unlock()
	listen := currentLANListen()
	port := "7866"
	if i := strings.LastIndex(listen, ":"); i >= 0 {
		port = listen[i+1:]
	}
	addrs := localIPv4s()
	urls := make([]string, 0, len(addrs))
	for _, ip := range addrs {
		urls = append(urls, fmt.Sprintf("http://%s:%s/v1", ip, port))
	}
	return map[string]any{
		"enabled":   enabled,
		"listen":    listen,
		"port":      port,
		"addresses": addrs,
		"urls":      urls,
	}
}

func handleLAN(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(lanStatus())
	case http.MethodPost:
		var body struct {
			Enabled bool `json:"enabled"`
		}
		raw, _ := io.ReadAll(io.LimitReader(r.Body, 64*1024))
		if len(raw) > 0 {
			_ = json.Unmarshal(raw, &body)
		}
		lanMu.Lock()
		var err error
		if body.Enabled {
			if err = startLANLocked(); err != nil {
				lanMu.Unlock()
				writeAPIError(w, http.StatusInternalServerError, "局域网监听失败: "+err.Error(), "server_error")
				return
			}
		} else {
			stopLANLocked()
		}
		lanMu.Unlock()
		cfgMu.Lock()
		cfg.LANEnabled = body.Enabled
		if strings.TrimSpace(cfg.LANListen) == "" {
			cfg.LANListen = "0.0.0.0:7866"
		}
		_ = writeConfig(cfgPath, cfg)
		cfgMu.Unlock()
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(lanStatus())
	default:
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET / POST", "invalid_request_error")
	}
}

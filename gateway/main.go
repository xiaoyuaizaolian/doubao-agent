package main

import (
	"context"
	"crypto/subtle"
	"flag"
	"log"
	"net/http"
	"strings"
	"time"
)

func withAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		got := r.Header.Get("Authorization")
		want := "Bearer " + currentAPIKey()
		if subtle.ConstantTimeCompare([]byte(got), []byte(want)) != 1 {
			w.Header().Set("WWW-Authenticate", `Bearer realm="doubao-agent"`)
			writeAPIError(w, http.StatusUnauthorized, "无效的 API Key，请使用 App 里显示的 sk- Key", "invalid_api_key")
			return
		}
		next(w, r)
	}
}

func withCORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func main() {
	configPath := flag.String("config", "config.json", "配置文件路径")
	flag.Parse()

	loadHostOverrides()
	if err := loadConfig(*configPath); err != nil {
		log.Fatalf("加载配置失败: %v", err)
	}
	loadKeepaliveConfig()
	loadModelsCache()
	ensureFreshModels()
	listen := currentListen()
	log.Printf("豆包 Agent 网关启动，监听 %s，账号数 %d", listen, len(accountSnapshot()))

	// 启动自动保活（定时 ping 维持登录会话）
	startKeepaliveLoop(context.Background())

	mux := buildMux()
	cfgMu.Lock()
	lanOn := cfg.LANEnabled
	cfgMu.Unlock()
	if lanOn {
		lanMu.Lock()
		if err := startLANLocked(); err != nil {
			log.Printf("局域网监听失败: %v", err)
		}
		lanMu.Unlock()
	}

	srv := &http.Server{
		Addr:              listen,
		Handler:           withCORS(mux),
		ReadHeaderTimeout: 15 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	if !strings.Contains(listen, "127.0.0.1") && !strings.Contains(listen, "localhost") && !strings.Contains(listen, "[::1]") {
		log.Fatalf("拒绝监听非回环地址: %s", listen)
	}
	if err := srv.ListenAndServe(); err != nil {
		log.Fatalf("监听失败: %v", err)
	}
}

func buildMux() *http.ServeMux {
	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = w.Write([]byte("ok"))
	})
	mux.HandleFunc("/v1/models", withAuth(handleModels))
	mux.HandleFunc("/v1/chat/completions", withAuth(handleChat))
	mux.HandleFunc("/v1/images/generations", withAuth(handleImages))
	mux.HandleFunc("/__admin/accounts", withAuth(handleAccounts))
	mux.HandleFunc("/__admin/accounts/check", withAuth(handleAccountsCheck))
	mux.HandleFunc("/__admin/usage", withAuth(handleUsage))
	mux.HandleFunc("/__admin/lan", withAuth(handleLAN))
	mux.HandleFunc("/__admin/work/models", withAuth(handleWorkModels))
	mux.HandleFunc("/__admin/work/quota", withAuth(handleWorkQuota))
	mux.HandleFunc("/__admin/stability", withAuth(handleStability))
	mux.HandleFunc("/__admin/keepalive", withAuth(handleKeepalive))
	mux.HandleFunc("/", handleWebUI)
	return mux
}

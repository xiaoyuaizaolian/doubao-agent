package main

// 自动保活：定时用每个账号发极小 ping，维持豆包登录会话活跃，
// 降低「完全登录过期」的频率。probeAccount 会顺带刷新 msToken/ttwid。

import (
	"context"
	"encoding/json"
	"log"
	"math/rand"
	"net/http"
	"sort"
	"sync"
	"time"
)

const defaultKeepaliveHours = 12

type keepaliveState struct {
	mu            sync.RWMutex
	enabled       bool
	intervalHours float64
	lastRun       time.Time
	nextRun       time.Time
	running       bool
	results       map[string]keepaliveResult
}

type keepaliveResult struct {
	OK        bool      `json:"ok"`
	At        time.Time `json:"at"`
	Error     string    `json:"error,omitempty"`
	NeedLogin bool      `json:"need_login,omitempty"`
}

var keepalive = &keepaliveState{
	enabled:       true,
	intervalHours: float64(defaultKeepaliveHours),
	results:       map[string]keepaliveResult{},
}

// keepaliveEnabled 读取配置开关（Config 里可选字段，通过 env 覆盖）。
func keepaliveEnabled() bool {
	keepalive.mu.RLock()
	defer keepalive.mu.RUnlock()
	return keepalive.enabled
}

// keepaliveInterval 返回保活间隔。
func keepaliveInterval() time.Duration {
	keepalive.mu.RLock()
	h := keepalive.intervalHours
	keepalive.mu.RUnlock()
	if h <= 0 {
		h = defaultKeepaliveHours
	}
	return time.Duration(h * float64(time.Hour))
}

// startKeepaliveLoop 启动后台保活循环。
func startKeepaliveLoop(ctx context.Context) {
	if !keepaliveEnabled() {
		log.Printf("自动保活已关闭")
		return
	}
	// 启动后先错峰等待（5~15 分钟），避免一开网关就打所有账号
	initial := time.Duration(5+rand.Intn(10)) * time.Minute
	keepalive.mu.Lock()
	keepalive.nextRun = time.Now().Add(initial)
	keepalive.mu.Unlock()
	log.Printf("自动保活已启动：每 %.1f 小时一次，首次约 %d 分钟后", keepalive.intervalHours, int(initial.Minutes()))

	go func() {
		timer := time.NewTimer(initial)
		defer timer.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-timer.C:
				runKeepaliveOnce(ctx)
				gap := keepaliveInterval()
				// 加 ±10% 抖动，避免固定时刻
				jitter := time.Duration((rand.Float64() - 0.5) * 0.2 * float64(gap))
				gap += jitter
				keepalive.mu.Lock()
				keepalive.nextRun = time.Now().Add(gap)
				keepalive.mu.Unlock()
				timer.Reset(gap)
			}
		}
	}()
}

// runKeepaliveOnce 对所有账号做一次保活 ping（错峰、并发受控）。
func runKeepaliveOnce(ctx context.Context) {
	keepalive.mu.Lock()
	if keepalive.running {
		keepalive.mu.Unlock()
		return
	}
	keepalive.running = true
	keepalive.lastRun = time.Now()
	keepalive.mu.Unlock()

	defer func() {
		keepalive.mu.Lock()
		keepalive.running = false
		keepalive.mu.Unlock()
	}()

	accs := accountSnapshot()
	if len(accs) == 0 {
		log.Printf("[保活] 没有账号，跳过")
		return
	}
	// 按健康度排序：先保活好账号，坏账号延后
	if stability != nil {
		accs = stability.rankAccounts(accs)
	}
	log.Printf("[保活] 开始，共 %d 个账号", len(accs))

	var wg sync.WaitGroup
	sem := make(chan struct{}, 2) // 最多 2 并发，避免同时打太多
	for _, acc := range accs {
		wg.Add(1)
		go func(a Account) {
			defer wg.Done()
			// 错峰：每个账号随机延迟 0~60 秒
			select {
			case <-ctx.Done():
				return
			case <-time.After(time.Duration(rand.Intn(60)) * time.Second):
			}
			sem <- struct{}{}
			defer func() { <-sem }()

			pingCtx, cancel := context.WithTimeout(ctx, 90*time.Second)
			defer cancel()
			err := probeAccount(pingCtx, a)
			res := keepaliveResult{OK: err == nil, At: time.Now()}
			if err != nil {
				res.Error = truncate(err.Error(), 200)
				res.NeedLogin = isAuthFailure(err.Error())
				// 保活失败不惩罚账号（不算入冷却），只记录
				log.Printf("[保活] 账号 %s 失败: %s", a.ID, res.Error)
			} else {
				// 成功则刷新健康度、清除冷却
				markAccountSuccess(a, "keepalive")
				log.Printf("[保活] 账号 %s 成功", a.ID)
			}
			keepalive.mu.Lock()
			keepalive.results[a.ID] = res
			keepalive.mu.Unlock()
			_ = res
		}(acc)
	}
	wg.Wait()
	log.Printf("[保活] 完成")
}

// handleKeepalive 查询/控制保活状态。
func handleKeepalive(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		keepalive.mu.RLock()
		snap := map[string]any{
			"enabled":        keepalive.enabled,
			"interval_hours": keepalive.intervalHours,
			"running":        keepalive.running,
			"last_run":       keepalive.lastRun,
			"next_run":       keepalive.nextRun,
		}
		results := map[string]keepaliveResult{}
		for k, v := range keepalive.results {
			results[k] = v
		}
		keepalive.mu.RUnlock()
		snap["results"] = results
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(snap)
		return
	}
	if r.Method == http.MethodPost {
		// 手动触发一次保活
		go runKeepaliveOnce(context.Background())
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "message": "保活已触发"})
		return
	}
	writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET / POST", "invalid_request_error")
}

// sortedAccountIDs 返回排序后的账号 ID（诊断用）。
func sortedAccountIDs(m map[string]keepaliveResult) []string {
	ids := make([]string, 0, len(m))
	for k := range m {
		ids = append(ids, k)
	}
	sort.Strings(ids)
	return ids
}

// loadKeepaliveConfig 从 Config 读取保活设置（在 loadConfig 之后调用）。
func loadKeepaliveConfig() {
	cfgMu.Lock()
	enabled := true
	hours := float64(defaultKeepaliveHours)
	if cfg != nil {
		if cfg.KeepaliveEnabled != nil {
			enabled = *cfg.KeepaliveEnabled
		}
		if cfg.KeepaliveHours > 0 {
			hours = cfg.KeepaliveHours
		}
	}
	cfgMu.Unlock()
	keepalive.mu.Lock()
	keepalive.enabled = enabled
	keepalive.intervalHours = hours
	keepalive.mu.Unlock()
}

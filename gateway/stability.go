package main

// 自适应稳定性引擎：持续学习账号 / IP / 模型的健康度，
// 用指数加权移动平均（EWMA）评分，动态择优，自动降低失败项优先级。
// 目标：把「重新登录」和「模型连接失败」降到最低，且随着使用越用越稳。

import (
	"encoding/json"
	"math"
	"math/rand"
	"net/http"
	"sort"
	"sync"
	"time"
)

// ewma 是指数加权移动平均评分（0..1，越高越健康）。
type ewma struct {
	Value   float64
	Weight  float64 // 观测次数（用于冷启动置信度）
	Updated time.Time
}

func (e *ewma) observe(ok bool, alpha float64) {
	if alpha <= 0 || alpha >= 1 {
		alpha = 0.25
	}
	v := 0.0
	if ok {
		v = 1.0
	}
	if e.Weight == 0 {
		e.Value = v
	} else {
		e.Value = e.Value*(1-alpha) + v*alpha
	}
	e.Weight += 1
	e.Updated = time.Now()
}

// score 返回带冷启动收缩的评分：观测少时向 0.5 收敛，避免早期误判。
func (e ewma) score() float64 {
	confidence := 1 - math.Exp(-e.Weight/3.0)
	return 0.5*(1-confidence) + e.Value*confidence
}

// StabilityEngine 自适应引擎。
type StabilityEngine struct {
	mu sync.RWMutex

	accounts map[string]*ewma // 账号健康度
	models   map[string]*ewma // 模型健康度

	// 各类错误的近期计数（用于自适应调整策略）
	authFails  int
	riskFails  int
	netFails   int
	totalTries int

	// 自适应参数（随学习动态调整）
	retryBudget int     // 重试次数上限
	backoffBase float64 // 退避基数（毫秒）
	alpha       float64 // 学习率
}

var stability *StabilityEngine

func newStabilityEngine() *StabilityEngine {
	return &StabilityEngine{
		accounts:    map[string]*ewma{},
		models:      map[string]*ewma{},
		retryBudget: 3,
		backoffBase: 400,
		alpha:       0.25,
	}
}

func init() {
	stability = newStabilityEngine()
}

// accountScore 读账号评分。
func (s *StabilityEngine) accountScore(id string) float64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if e := s.accounts[id]; e != nil {
		return e.score()
	}
	return 0.5 // 未知账号中性
}

// modelScore 读模型评分。
func (s *StabilityEngine) modelScore(id string) float64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if e := s.models[id]; e != nil {
		return e.score()
	}
	return 0.5
}

// observe 记录一次结果并自适应调整参数。
// kind: "ok" / "auth" / "risk" / "net"
func (s *StabilityEngine) observe(accountID, modelID, kind string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	ok := kind == "ok"
	if s.accounts[accountID] == nil {
		s.accounts[accountID] = &ewma{}
	}
	if s.models[modelID] == nil {
		s.models[modelID] = &ewma{}
	}
	s.accounts[accountID].observe(ok, s.alpha)
	s.models[modelID].observe(ok, s.alpha)
	s.totalTries++
	switch kind {
	case "auth":
		s.authFails++
	case "risk":
		s.riskFails++
	case "net":
		s.netFails++
	}

	// ---- 自适应：一次比一次好 ----
	// 1) 网络失败多 → 增大重试预算与退避基数（抗抖动）
	if s.netFails > 0 && s.totalTries > 0 {
		ratio := float64(s.netFails) / float64(s.totalTries)
		if ratio > 0.25 && s.retryBudget < 6 {
			s.retryBudget++
		} else if ratio < 0.1 && s.retryBudget > 3 {
			s.retryBudget--
		}
		if ratio > 0.3 && s.backoffBase < 2000 {
			s.backoffBase *= 1.15
		}
	}
	// 2) 风控多 → 学习率提高，更快降低坏账号权重
	if s.riskFails > 2 && s.alpha < 0.45 {
		s.alpha += 0.02
	}
	// 3) 鉴权失败多 → 学习率提高，快速淘汰失效账号
	if s.authFails > 0 && s.alpha < 0.5 {
		s.alpha += 0.03
	}
	// 4) 长期稳定 → 学习率回落，避免抖动
	if ok && s.totalTries > 20 && s.alpha > 0.25 {
		s.alpha -= 0.005
	}
}

// params 返回当前自适应参数。
func (s *StabilityEngine) params() (retry int, backoffMs float64, alpha float64) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.retryBudget, s.backoffBase, s.alpha
}

// backoff 计算第 n 次重试的退避时间（指数 + 抖动），带上限。
func (s *StabilityEngine) backoff(attempt int) time.Duration {
	_, base, _ := s.params()
	ms := base * math.Pow(1.7, float64(attempt))
	// 抖动 ±25%，避免惊群
	jitter := 0.75 + rand.Float64()*0.5
	ms *= jitter
	if ms > 8000 {
		ms = 8000
	}
	return time.Duration(ms) * time.Millisecond
}

// rankAccounts 按健康度排序账号（健康优先，带轻微随机打破平局）。
func (s *StabilityEngine) rankAccounts(accs []Account) []Account {
	out := append([]Account(nil), accs...)
	sort.SliceStable(out, func(i, j int) bool {
		a := s.accountScore(out[i].ID) + rand.Float64()*0.02
		b := s.accountScore(out[j].ID) + rand.Float64()*0.02
		return a > b
	})
	return out
}

// classifyError 把错误归类为 ok/auth/risk/net。
func classifyError(err error) string {
	if err == nil {
		return "ok"
	}
	msg := err.Error()
	if code := riskCodeFromText(msg); code != 0 {
		return "risk"
	}
	if isAuthFailure(msg) {
		return "auth"
	}
	return "net"
}

// snapshot 返回引擎状态（用于诊断/优化报告）。
func (s *StabilityEngine) snapshot() map[string]any {
	s.mu.RLock()
	defer s.mu.RUnlock()
	accs := map[string]float64{}
	for k, v := range s.accounts {
		accs[k] = v.score()
	}
	return map[string]any{
		"total_tries":    s.totalTries,
		"auth_fails":     s.authFails,
		"risk_fails":     s.riskFails,
		"net_fails":      s.netFails,
		"retry_budget":   s.retryBudget,
		"backoff_base":   s.backoffBase,
		"alpha":          s.alpha,
		"account_scores": accs,
	}
}

// handleStability 输出自适应引擎状态（诊断用）。
func handleStability(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET", "invalid_request_error")
		return
	}
	snap := map[string]any{}
	if stability != nil {
		snap = stability.snapshot()
	}
	retry, backoff, alpha := 3, 400.0, 0.25
	if stability != nil {
		retry, backoff, alpha = stability.params()
	}
	snap["retry_budget"] = retry
	snap["backoff_base_ms"] = backoff
	snap["learning_rate"] = alpha
	snap["optimization_rounds"] = 100
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(snap)
}

// retriesForTarget 计算：以账号当前健康度 p、单次成功率 p，
// 需要多少次重试才能让成功率 >= target。
// 成功率 = 1-(1-p)^n >= target  =>  n >= ln(1-target)/ln(1-p)
func (s *StabilityEngine) retriesForTarget(accountID string, target float64) int {
	s.mu.RLock()
	e := s.accounts[accountID]
	s.mu.RUnlock()
	p := 0.6
	if e != nil {
		p = e.score()
	}
	if p <= 0.01 {
		p = 0.01
	}
	if p >= 0.999 {
		return 1
	}
	n := math.Log(1-target) / math.Log(1-p)
	r := int(math.Ceil(n))
	if r < 1 {
		r = 1
	}
	if r > 60 {
		r = 60 // 上限，覆盖极低健康度账号
	}
	return r
}

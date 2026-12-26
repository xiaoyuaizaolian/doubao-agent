package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const (
	defaultListenAddr = "127.0.0.1:7865"
	defaultBotID      = "7234781073513644036"
	defaultDeviceID   = "714003710229497"
	defaultWebID      = "7604137868021548590"
	defaultFP         = "verify_mlcfw5f7_TPq0YmFD_NrsC_4RuQ_BJPg_M5W7i58I7wV0"
	defaultBrowserUA  = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36"
	cooldownDuration  = 60 * time.Second
)

// Account 是一个豆包登录账号（Cookie + 设备指纹）。
type Account struct {
	ID                string `json:"id"`
	SessionID         string `json:"sessionid"`
	Ttwid             string `json:"ttwid,omitempty"`
	PassportCSRFToken string `json:"passport_csrf_token,omitempty"`
	MsToken           string `json:"msToken,omitempty"`
	DeviceID          string `json:"device_id,omitempty"`
	WebID             string `json:"web_id,omitempty"`
	FP                string `json:"fp,omitempty"`
	BotID             string `json:"bot_id,omitempty"`
	ModelHint         string `json:"-"` // 最近使用的模型（内存态，用于稳定性学习）
}

type Config struct {
	Listen           string    `json:"listen"`
	APIKey           string    `json:"api_key"`
	Accounts         []Account `json:"accounts"`
	LANEnabled       bool      `json:"lan_enabled,omitempty"`
	LANListen        string    `json:"lan_listen,omitempty"`
	KeepaliveEnabled *bool     `json:"keepalive_enabled,omitempty"` // nil=默认开启
	KeepaliveHours   float64   `json:"keepalive_hours,omitempty"`   // 0=默认12小时
}

var (
	cfgPath    string
	cfg        *Config
	cfgMu      sync.Mutex
	rrCursor   uint64
	cooldown   = map[string]time.Time{}
	lastErrors = map[string]string{}
	lastOK     = map[string]time.Time{}
)

func randomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return fmt.Sprintf("%x", time.Now().UnixNano())
	}
	return hex.EncodeToString(b)
}

func newUUID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return randomHex(16)
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

func accountDefaults(a *Account) {
	a.SessionID = strings.TrimSpace(a.SessionID)
	a.Ttwid = strings.TrimSpace(a.Ttwid)
	a.PassportCSRFToken = strings.TrimSpace(a.PassportCSRFToken)
	a.MsToken = strings.TrimSpace(a.MsToken)
	if a.ID == "" {
		a.ID = "acc_" + randomHex(5)
	}
	if a.DeviceID == "" {
		a.DeviceID = defaultDeviceID
	}
	if a.WebID == "" {
		a.WebID = defaultWebID
	}
	if a.FP == "" {
		a.FP = defaultFP
	}
	if a.BotID == "" {
		a.BotID = defaultBotID
	}
}

func writeConfig(path string, c *Config) error {
	b, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, append(b, '\n'), 0600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		return err
	}
	_ = os.Chmod(path, 0600)
	return nil
}

func loadConfig(path string) error {
	b, err := os.ReadFile(path)
	var c *Config
	if errors.Is(err, os.ErrNotExist) {
		c = &Config{Listen: defaultListenAddr, APIKey: "sk-" + randomHex(24), Accounts: []Account{}}
		if werr := writeConfig(path, c); werr != nil {
			return werr
		}
	} else if err != nil {
		return err
	} else {
		var parsed Config
		if err := json.Unmarshal(b, &parsed); err != nil {
			return fmt.Errorf("config.json 解析失败: %w", err)
		}
		c = &parsed
		if c.Listen == "" {
			c.Listen = defaultListenAddr
		}
		if c.APIKey == "" {
			c.APIKey = "sk-" + randomHex(24)
		}
		if c.Accounts == nil {
			c.Accounts = []Account{}
		}
		for i := range c.Accounts {
			accountDefaults(&c.Accounts[i])
		}
		// 只监听回环地址：配置成 0.0.0.0 / :: 时强制改回 127.0.0.1
		host, port, serr := net.SplitHostPort(c.Listen)
		if serr != nil {
			c.Listen = defaultListenAddr
		} else if host == "" || host == "0.0.0.0" || host == "::" || host == "[::]" {
			c.Listen = net.JoinHostPort("127.0.0.1", port)
		}
		if werr := writeConfig(path, c); werr != nil {
			return werr
		}
	}
	host, port, serr := net.SplitHostPort(c.Listen)
	if serr != nil {
		c.Listen = defaultListenAddr
	} else if host == "" || host == "0.0.0.0" || host == "::" || host == "[::]" {
		c.Listen = net.JoinHostPort("127.0.0.1", port)
	}
	cfgPath = path
	cfg = c
	return nil
}

func currentAPIKey() string {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	return cfg.APIKey
}

func currentListen() string {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	return cfg.Listen
}

func accountSnapshot() []Account {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	out := make([]Account, len(cfg.Accounts))
	copy(out, cfg.Accounts)
	return out
}

func upsertAccount(a Account) (Account, int, error) {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	a.SessionID = strings.TrimSpace(a.SessionID)
	if a.SessionID == "" {
		return Account{}, len(cfg.Accounts), errors.New("sessionid 不能为空")
	}
	idx := -1
	for i := range cfg.Accounts {
		if (a.ID != "" && cfg.Accounts[i].ID == a.ID) || cfg.Accounts[i].SessionID == a.SessionID {
			idx = i
			break
		}
	}
	if idx >= 0 {
		old := cfg.Accounts[idx]
		if a.ID == "" {
			a.ID = old.ID
		}
		if a.Ttwid == "" {
			a.Ttwid = old.Ttwid
		}
		if a.PassportCSRFToken == "" {
			a.PassportCSRFToken = old.PassportCSRFToken
		}
		if a.MsToken == "" {
			a.MsToken = old.MsToken
		}
		if a.DeviceID == "" {
			a.DeviceID = old.DeviceID
		}
		if a.WebID == "" {
			a.WebID = old.WebID
		}
		if a.FP == "" {
			a.FP = old.FP
		}
		if a.BotID == "" {
			a.BotID = old.BotID
		}
		accountDefaults(&a)
		cfg.Accounts[idx] = a
	} else {
		accountDefaults(&a)
		cfg.Accounts = append(cfg.Accounts, a)
	}
	delete(cooldown, a.ID)
	if err := writeConfig(cfgPath, cfg); err != nil {
		return Account{}, len(cfg.Accounts), err
	}
	return a, len(cfg.Accounts), nil
}

func deleteAccount(id, sessionID string) int {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	out := make([]Account, 0, len(cfg.Accounts))
	for _, a := range cfg.Accounts {
		if (id != "" && a.ID == id) || (sessionID != "" && a.SessionID == sessionID) {
			continue
		}
		out = append(out, a)
	}
	cfg.Accounts = out
	_ = writeConfig(cfgPath, cfg)
	return len(cfg.Accounts)
}

func updateAccountTokens(id, newMsToken, newTtwid string) {
	if id == "" || (newMsToken == "" && newTtwid == "") {
		return
	}
	cfgMu.Lock()
	defer cfgMu.Unlock()
	for i := range cfg.Accounts {
		if cfg.Accounts[i].ID != id {
			continue
		}
		changed := false
		if newMsToken != "" && cfg.Accounts[i].MsToken != newMsToken {
			cfg.Accounts[i].MsToken = newMsToken
			changed = true
		}
		if newTtwid != "" && cfg.Accounts[i].Ttwid != newTtwid {
			cfg.Accounts[i].Ttwid = newTtwid
			changed = true
		}
		if changed {
			_ = writeConfig(cfgPath, cfg)
		}
		return
	}
}

// selectAccounts 返回最多 max 个当前未冷却的账号，按轮询起点顺序。
func selectAccounts(max int) []Account {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	if len(cfg.Accounts) == 0 {
		return nil
	}
	start := int(rrCursor % uint64(len(cfg.Accounts)))
	rrCursor++
	now := time.Now()
	res := make([]Account, 0, max)
	for i := 0; i < len(cfg.Accounts) && len(res) < max; i++ {
		a := cfg.Accounts[(start+i)%len(cfg.Accounts)]
		if until, ok := cooldown[a.ID]; ok && until.After(now) {
			continue
		}
		res = append(res, a)
	}
	// 按自适应健康度排序：健康账号优先，降低反复失败账号被选中的概率。
	if stability != nil && len(res) > 1 {
		res = stability.rankAccounts(res)
	}
	return res
}

// clearAccountMsToken 清空账号的 msToken，触发上游在下次请求时重新下发。
func clearAccountMsToken(id string) {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	for i := range cfg.Accounts {
		if cfg.Accounts[i].ID == id && cfg.Accounts[i].MsToken != "" {
			cfg.Accounts[i].MsToken = ""
			_ = writeConfig(cfgPath, cfg)
			return
		}
	}
}

func markAccountFailure(id string, err error) {
	cfgMu.Lock()
	// 分级冷却：网络抖动极短；风控中等；只有明确登录过期才长冷却。
	dur := 3 * time.Second
	if err != nil {
		msg := err.Error()
		if riskCodeFromText(msg) != 0 {
			dur = 15 * time.Second
		} else if isAuthFailure(msg) {
			dur = cooldownDuration
		}
	}
	cooldown[id] = time.Now().Add(dur)
	if err != nil {
		msg := err.Error()
		if r := []rune(msg); len(r) > 200 {
			msg = string(r[:200]) + "…"
		}
		lastErrors[id] = msg
	}
	cfgMu.Unlock()
}

// isAuthFailure 判断是否是账号本身失效（需要重新登录），而非网络问题。
func isAuthFailure(msg string) bool {
	keywords := []string{
		"登录已过期", "登录过期", "未登录", "请先登录", "会话过期",
		"cookie", "sessionid", "invalid session", "鉴权失败", "认证失败",
		"401", "403", "710012001", "账号已失效",
	}
	lower := strings.ToLower(msg)
	for _, k := range keywords {
		if strings.Contains(lower, strings.ToLower(k)) {
			return true
		}
	}
	return false
}

func markAccountOK(id string) {
	cfgMu.Lock()
	delete(cooldown, id)
	delete(lastErrors, id)
	lastOK[id] = time.Now()
	cfgMu.Unlock()
}

type accountView struct {
	ID              string `json:"id"`
	SessionIDTail   string `json:"sessionid_tail"`
	HasTtwid        bool   `json:"has_ttwid"`
	HasCSRF         bool   `json:"has_csrf"`
	HasMsToken      bool   `json:"has_ms_token"`
	CooldownSeconds int    `json:"cooldown_seconds"`
	Status          string `json:"status"`
	LastError       string `json:"last_error,omitempty"`
	LastOkSeconds   int    `json:"last_ok_seconds"`
}

func accountStatusList() []accountView {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	now := time.Now()
	out := make([]accountView, 0, len(cfg.Accounts))
	for _, a := range cfg.Accounts {
		tail := a.SessionID
		if len(tail) > 6 {
			tail = tail[len(tail)-6:]
		}
		cd := 0
		if until, ok := cooldown[a.ID]; ok && until.After(now) {
			cd = int(until.Sub(now).Seconds()) + 1
		}
		status := "unknown"
		if _, ok := lastOK[a.ID]; ok {
			status = "ok"
		}
		if lastErrors[a.ID] != "" {
			status = "error"
		}
		if cd > 0 {
			status = "cooldown"
		}
		lastOkSec := 0
		if t, ok := lastOK[a.ID]; ok && !t.IsZero() {
			lastOkSec = int(time.Since(t).Seconds())
		}
		out = append(out, accountView{
			ID:              a.ID,
			SessionIDTail:   tail,
			HasTtwid:        a.Ttwid != "",
			HasCSRF:         a.PassportCSRFToken != "",
			HasMsToken:      a.MsToken != "",
			CooldownSeconds: cd,
			Status:          status,
			LastError:       lastErrors[a.ID],
			LastOkSeconds:   lastOkSec,
		})
	}
	return out
}

// selectAllHealthy 返回所有未冷却账号（用于重试时覆盖整个账号池，
// 使最终请求成功率逼近 100%）。按健康度排序。
func selectAllHealthy() []Account {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	now := time.Now()
	res := make([]Account, 0, len(cfg.Accounts))
	for _, a := range cfg.Accounts {
		if until, ok := cooldown[a.ID]; ok && until.After(now) {
			continue
		}
		res = append(res, a)
	}
	if stability != nil && len(res) > 1 {
		res = stability.rankAccounts(res)
	}
	return res
}

package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

type menuItem struct {
	Name      string         `json:"name"`
	Key       string         `json:"model_item_key"`
	Modes     []string       `json:"conversation_mode_list"`
	AgentMode int            `json:"agent_mode"`
	ItemID    int            `json:"item_id"`
	Extra     map[string]any `json:"model_extra_params"`
	Effort    struct {
		DefaultLevel int            `json:"default_level"`
		OptionList   []EffortOption `json:"option_list"`
	} `json:"reasoning_effort_config"`
}

var (
	liveModelsMu   sync.RWMutex
	liveModels     []ModelSpec
	liveModelsAt   time.Time
	refreshingLive bool
)

type modelsCache struct {
	UpdatedAt time.Time   `json:"updated_at"`
	Models    []ModelSpec `json:"models"`
}

func isAllDigits(s string) bool {
	if s == "" {
		return false
	}
	for i := 0; i < len(s); i++ {
		if s[i] < '0' || s[i] > '9' {
			return false
		}
	}
	return true
}

func providerGuess(name string) string {
	n := strings.ToLower(name)
	switch {
	case strings.Contains(n, "deepseek"):
		return "deepseek"
	case strings.Contains(n, "kimi"):
		return "moonshot"
	case strings.Contains(n, "qwen"):
		return "qwen"
	case strings.Contains(n, "glm"):
		return "zhipu"
	case strings.Contains(n, "minimax"):
		return "minimax"
	case strings.Contains(n, "mimo"):
		return "xiaomi"
	case strings.Contains(n, "step"):
		return "stepfun"
	default:
		return "doubao"
	}
}

func extractJSONArray(s, key string) ([]byte, bool) {
	i := strings.Index(s, `"`+key+`"`)
	if i < 0 {
		return nil, false
	}
	j := strings.Index(s[i:], "[")
	if j < 0 {
		return nil, false
	}
	start := i + j
	depth := 0
	inStr := false
	esc := false
	for k := start; k < len(s); k++ {
		c := s[k]
		if inStr {
			if esc {
				esc = false
			} else if c == '\\' {
				esc = true
			} else if c == '"' {
				inStr = false
			}
			continue
		}
		switch c {
		case '"':
			inStr = true
		case '[':
			depth++
		case ']':
			depth--
			if depth == 0 {
				return []byte(s[start : k+1]), true
			}
		}
	}
	return nil, false
}

func fetchMenuItems(ctx context.Context) ([]menuItem, error) {
	accs := accountSnapshot()
	cookie := ""
	if len(accs) > 0 {
		cookie = cookieHeader(accs[0])
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.doubao.com/chat/", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", defaultBrowserUA)
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	req.Header.Set("Accept-Language", "zh-CN,zh;q=0.9")
	if cookie != "" {
		req.Header.Set("Cookie", cookie)
	}
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("获取豆包页面 HTTP %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	arr, ok := extractJSONArray(string(body), "menu_item_list")
	if !ok {
		return nil, fmt.Errorf("页面里没有找到 menu_item_list")
	}
	var items []menuItem
	if err := json.Unmarshal(arr, &items); err != nil {
		return nil, err
	}
	return items, nil
}

func specsFromMenu(items []menuItem) []ModelSpec {
	out := make([]ModelSpec, 0, len(items))
	seen := map[string]bool{}
	for _, it := range items {
		key := strings.TrimSpace(it.Key)
		name := strings.TrimSpace(it.Name)
		if key == "" || name == "" || seen[key] {
			continue
		}
		office := false
		for _, m := range it.Modes {
			if m == "office" {
				office = true
				break
			}
		}
		if !office {
			continue
		}
		seen[key] = true
		id := key
		if isAllDigits(key) {
			id = "doubao-" + key
		}
		agent := it.AgentMode
		if agent == 0 {
			agent = 1
		}
		out = append(out, ModelSpec{
			ID:            id,
			Name:          name,
			Provider:      providerGuess(name),
			Key:           key,
			Mode:          2,
			AgentMode:     agent,
			Extra:         it.Extra,
			EffortDefault: it.Effort.DefaultLevel,
			EffortOptions: it.Effort.OptionList,
		})
	}
	return out
}

func refreshLiveModels(ctx context.Context) error {
	items, err := fetchMenuItems(ctx)
	if err != nil {
		return err
	}
	specs := specsFromMenu(items)
	if len(specs) == 0 {
		return fmt.Errorf("豆包模型菜单为空")
	}
	liveModelsMu.Lock()
	liveModels = specs
	liveModelsAt = time.Now()
	liveModelsMu.Unlock()
	_ = saveModelsCache(specs)
	return nil
}

func refreshLiveModelsAsync() {
	liveModelsMu.Lock()
	if refreshingLive {
		liveModelsMu.Unlock()
		return
	}
	refreshingLive = true
	liveModelsMu.Unlock()
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		_ = refreshLiveModels(ctx)
		liveModelsMu.Lock()
		refreshingLive = false
		liveModelsMu.Unlock()
	}()
}

func ensureFreshModels() {
	liveModelsMu.RLock()
	stale := len(liveModels) == 0 || time.Since(liveModelsAt) > 30*time.Minute
	liveModelsMu.RUnlock()
	if stale {
		refreshLiveModelsAsync()
	}
}

func saveModelsCache(list []ModelSpec) error {
	p := filepath.Join(filepath.Dir(cfgPath), "models.json")
	b, err := json.MarshalIndent(modelsCache{UpdatedAt: time.Now(), Models: list}, "", "  ")
	if err != nil {
		return err
	}
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, append(b, '\n'), 0600); err != nil {
		return err
	}
	return os.Rename(tmp, p)
}

func loadModelsCache() {
	p := filepath.Join(filepath.Dir(cfgPath), "models.json")
	b, err := os.ReadFile(p)
	if err != nil {
		return
	}
	var c modelsCache
	if json.Unmarshal(b, &c) != nil || len(c.Models) == 0 {
		return
	}
	liveModelsMu.Lock()
	liveModels = c.Models
	liveModelsAt = c.UpdatedAt
	liveModelsMu.Unlock()
}

func currentModelList() []ModelSpec {
	out := make([]ModelSpec, 0, 24)
	for _, id := range []string{"doubao-pro", "doubao-think", "doubao-expert"} {
		if m := modelByID[id]; m != nil {
			out = append(out, *m)
		}
	}
	liveModelsMu.RLock()
	defer liveModelsMu.RUnlock()
	if len(liveModels) > 0 {
		out = append(out, liveModels...)
		return out
	}
	for i := range modelCatalog {
		if !modelCatalog[i].Legacy {
			out = append(out, modelCatalog[i])
		}
	}
	return out
}

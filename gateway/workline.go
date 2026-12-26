package main

// 豆包工作原生线路（自有实现，不依赖任何第三方插件）。
// 与现有 samantha 网页对话线路的区别：
//   - 接口 aid=1044603，走 /chat/completion（工作模式）
//   - 开启 commerce_credit_config_enable=1，调用会消耗豆包工作额度池（签到/邀请赠送的额度在这里）
//   - 模型目录来自 /alice/user/launch + /alice/slot/action_bar_v3/brief_list，含「自动·小额免费」档
//   - 额度查询 /alice/commerce/sale/subscription/overview/

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const workOrigin = "https://www.doubao.com"

var workRoutes = map[string]string{
	"identity": "/passport/account/info/v2/",
	"launch":   "/alice/user/launch",
	"models":   "/alice/slot/action_bar_v3/brief_list",
	"quota":    "/alice/commerce/sale/subscription/overview/",
}

// workModel 是豆包工作模型目录里的一项。
type workModel struct {
	ID         string
	Name       string
	ModeID     string
	AgentMode  int
	DeepThink  int
	Extra      map[string]any
	ProviderID string
}

var (
	workCatalogMu    sync.RWMutex
	workCatalogCache = map[string]*workCatalog{}
)

type workCatalog struct {
	Bot    string
	Models map[string]workModel
	At     time.Time
}

// workEndpoint 按参考实现构造工作模式接口 URL（固定域名，不跟随重定向）。
func workEndpoint(route string, acc Account) string {
	u, _ := url.Parse(workRoutes[route])

	if route == "identity" {
		q := url.Values{}
		q.Set("account_sdk_source", "web")
		q.Set("sdk_version", "2.2.5")
		q.Set("aid", "582478")
		q.Set("real_aid", "582478")
		q.Set("device_platform", "web")
		q.Set("samantha_web", "1")
		q.Set("use-olympus-account", "1")
		u.RawQuery = q.Encode()
		return workOrigin + u.String()
	}

	q := url.Values{}
	q.Set("aid", "1044603")
	q.Set("real_aid", "1044603")
	q.Set("device_platform", "web")
	q.Set("version_code", "20800")
	q.Set("samantha_web", "1")
	q.Set("web_platform", "desktop")
	q.Set("doubao_device_platform", "desktop")
	q.Set("client_platform", "pc_client")
	q.Set("pkg_type", "release_version")
	q.Set("runtime", "web")
	q.Set("runtime_version", "3.42.2")
	q.Set("pc_version", "2.33.5")
	q.Set("doubao_pc_version", "2.33.5")
	q.Set("use-olympus-account", "1")
	q.Set("language", "zh")
	q.Set("region", "CN")
	q.Set("sys_region", "CN")
	if acc.DeviceID != "" {
		q.Set("device_id", acc.DeviceID)
		q.Set("fp", "verify_"+acc.DeviceID)
	}
	if acc.WebID != "" {
		q.Set("web_id", acc.WebID)
	}
	u.RawQuery = q.Encode()
	return workOrigin + u.String()
}

// workRequest 发起一个工作模式请求（固定域名、禁止重定向）。
func workRequest(ctx context.Context, acc Account, route string, body any) ([]byte, error) {
	var reader io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		reader = bytes.NewReader(b)
	}
	method := http.MethodPost
	if route == "identity" {
		method = http.MethodGet
	}
	req, err := http.NewRequestWithContext(ctx, method, workEndpoint(route, acc), reader)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Cookie", cookieHeader(acc))
	req.Header.Set("Origin", workOrigin)
	req.Header.Set("Referer", workOrigin+"/chat/")
	req.Header.Set("Agw-Js-Conv", "str")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", defaultBrowserUA)

	client := &http.Client{
		Transport:     upstreamClient.Transport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse },
		Timeout:       30 * time.Second,
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("豆包工作请求失败: %w", err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode == 401 {
		return nil, &UpstreamError{Status: 401, Message: "豆包登录会话已失效，请重新登录"}
	}
	if resp.StatusCode != 200 {
		return nil, &UpstreamError{Status: resp.StatusCode, Message: fmt.Sprintf("豆包工作 HTTP %d: %s", resp.StatusCode, truncate(string(data), 300))}
	}
	var obj map[string]any
	if json.Unmarshal(data, &obj) == nil {
		if code := workCode(obj); code == 710022004 {
			return nil, &RiskControlError{Code: 710022004, Message: "豆包工作要求人工验证（710022004），请在网页完成验证"}
		} else if code != 0 {
			return nil, &UpstreamError{Status: 200, Message: fmt.Sprintf("豆包工作错误 code=%d", code)}
		}
	}
	return data, nil
}

func workCode(obj map[string]any) int {
	for _, k := range []string{"code", "upstream_code", "error_code", "status_code"} {
		if v, ok := obj[k]; ok {
			if n, err := strconv.Atoi(fmt.Sprint(v)); err == nil && n != 0 {
				return n
			}
		}
	}
	return 0
}

// parseWorkCatalog 解析 launch + brief_list 返回的模型目录。
func parseWorkCatalog(launchData, modelsData []byte) (*workCatalog, error) {
	var launch map[string]any
	if err := json.Unmarshal(launchData, &launch); err != nil {
		return nil, err
	}
	bot := asString(launch["data"].(map[string]any)["assistant_bot_id"])
	if bot == "" {
		bot = asString(launch["assistant_bot_id"])
	}
	if bot == "" {
		return nil, fmt.Errorf("豆包工作未返回助手信息")
	}
	var raw map[string]any
	if err := json.Unmarshal(modelsData, &raw); err != nil {
		return nil, err
	}
	data, _ := raw["data"].(map[string]any)
	cat := &workCatalog{Bot: bot, Models: map[string]workModel{}, At: time.Now()}

	record := func(entry map[string]any, mode map[string]any) {
		id := asString(entry["model_item_key"])
		if id == "" {
			id = asString(entry["item_id"])
		}
		if id == "" {
			return
		}
		modeID := asString(entry["default_mode"])
		agentMode := 0
		if mode != nil {
			modeID = asString(mode["mode_id"])
			agentMode = asInt(mode["agent_mode"])
		}
		if agentMode == 0 {
			agentMode = asInt(entry["agent_mode"])
		}
		depth := asInt(entry["menu_type"])
		deep := depth
		if modeID == "2" && depth == 4 {
			deep = 3
		}
		extra := map[string]any{}
		if e, ok := entry["model_extra_params"].(map[string]any); ok {
			extra = e
		} else if s := asString(entry["model_extra_params"]); s != "" {
			_ = json.Unmarshal([]byte(s), &extra)
		}
		name := asString(entry["name"])
		if name == "" {
			name = id
		}
		m := workModel{ID: id, Name: name, ModeID: modeID, AgentMode: agentMode, DeepThink: deep, Extra: extra}
		if p, ok := extra["provider_id"].(string); ok {
			m.ProviderID = p
		}
		cat.Models[id] = m
	}

	// 新版 menu_conf_v2
	dataObj, _ := data["entry_list"].([]any)
	for _, item := range dataObj {
		entry, _ := item.(map[string]any)
		conf, _ := entry["active_switch_conf"].(map[string]any)
		if conf == nil {
			continue
		}
		v2, _ := conf["menu_conf_v2"].(map[string]any)
		if v2 != nil {
			if modes, ok := v2["mode_list"].(map[string]any); ok {
				if list, ok := modes["item_list"].([]any); ok {
					for _, mi := range list {
						mode, _ := mi.(map[string]any)
						if ml, ok := mode["model_list"].(map[string]any); ok {
							if models, ok := ml["item_list"].([]any); ok {
								for _, mo := range models {
									mm, _ := mo.(map[string]any)
									record(mm, mode)
								}
							}
						}
					}
				}
			}
		}
	}
	return cat, nil
}

// workGetCatalog 取（带缓存的）模型目录。
func workGetCatalog(ctx context.Context, acc Account) (*workCatalog, error) {
	key := acc.ID
	workCatalogMu.RLock()
	c := workCatalogCache[key]
	if c != nil && time.Since(c.At) < 5*time.Minute {
		workCatalogMu.RUnlock()
		return c, nil
	}
	workCatalogMu.RUnlock()

	launch, err := workRequest(ctx, acc, "launch", map[string]any{})
	if err != nil {
		return nil, err
	}
	models, err := workRequest(ctx, acc, "models", map[string]any{"language_code": "zh", "bot_id": extractBot(launch)})
	if err != nil {
		return nil, err
	}
	cat, err := parseWorkCatalog(launch, models)
	if err != nil {
		return nil, err
	}
	workCatalogMu.Lock()
	workCatalogCache[key] = cat
	workCatalogMu.Unlock()
	return cat, nil
}

func extractBot(launch []byte) string {
	var o map[string]any
	if json.Unmarshal(launch, &o) != nil {
		return ""
	}
	if d, ok := o["data"].(map[string]any); ok {
		if b := asString(d["assistant_bot_id"]); b != "" {
			return b
		}
	}
	return asString(o["assistant_bot_id"])
}

// workQuota 查询豆包工作额度（含签到/邀请赠送的奖励额度）。
func workQuota(ctx context.Context, acc Account) (map[string]any, error) {
	data, err := workRequest(ctx, acc, "quota", map[string]any{"product_line": "membership"})
	if err != nil {
		return nil, err
	}
	var obj map[string]any
	if json.Unmarshal(data, &obj) != nil {
		return nil, fmt.Errorf("额度响应格式有误")
	}
	root := obj
	if d, ok := obj["data"].(map[string]any); ok {
		root = d
	}
	windows := []map[string]any{}
	collect := func(sectionName string) {
		section, _ := root[sectionName].(map[string]any)
		groups, _ := section["window_limit_groups"].([]any)
		for _, g := range groups {
			gm, _ := g.(map[string]any)
			limits, _ := gm["window_limits"].([]any)
			for _, l := range limits {
				lm, _ := l.(map[string]any)
				windows = append(windows, map[string]any{
					"group":     asString(gm["feature_group_name"]),
					"type":      asInt(lm["window_type"]),
					"used":      lm["used_amount"],
					"total":     lm["total_amount"],
					"percent":   lm["used_percent"],
					"unlimited": lm["unlimited"],
				})
			}
		}
	}
	for _, s := range []string{"window_limit_section", "enterprise_window_limit_section", "quota_package_section", "incentive_quota_section"} {
		collect(s)
	}
	return map[string]any{"windows": windows, "raw_plan": asString(root["membership_display_name"])}, nil
}

// workAvailable 判断账号是否可用于工作线路（有 sessionid）。
func workAvailable(acc Account) bool {
	return strings.TrimSpace(acc.SessionID) != ""
}

// workBuildBody 构造豆包工作 /chat/completion 请求体。
// 关键：option.agent_mode / model_config / aggregate_params 带模型信息，
// ext.commerce_credit_config_enable=1 开启积分扣费（用工作额度池）。
func workBuildBody(prompt, botID string, m workModel, effort int) []byte {
	now := time.Now().UnixMilli()
	block := map[string]any{
		"block_type": 10000,
		"content": map[string]any{
			"text_block":     map[string]any{"text": prompt, "icon_url": "", "icon_url_dark": "", "summary": ""},
			"pc_event_block": "",
		},
		"block_id":      newUUID(),
		"parent_id":     "",
		"meta_info":     []any{},
		"append_fields": []any{},
	}
	deep := m.DeepThink
	if effort > 0 {
		deep = effort
	}
	option := map[string]any{
		"create_time_ms":           now,
		"need_create_conversation": true,
		"conversation_init_option": map[string]any{"need_ack_conversation": true},
		"need_deep_think":          deep,
		"is_audio":                 false,
		"answer_with_suggest":      false,
		"tts_switch":               false,
		"is_regen":                 false,
		"is_replace":               false,
		"unique_key":               newUUID(),
		"start_seq":                0,
		"sse_recv_event_options":   map[string]any{"support_chunk_delta": true},
		"message_storage_type":     0,
	}
	ext := map[string]any{
		"use_deep_think":                strconv.Itoa(deep),
		"sub_conv_firstmet_type":        "1",
		"commerce_credit_config_enable": "1", // 开启积分扣费，使用豆包工作额度
	}
	if m.AgentMode != 0 || m.ModeID != "" {
		option["agent_mode"] = m.AgentMode
		option["model_config"] = map[string]any{"model_item_key": m.ID, "model_extra_params": m.Extra}
		mode := m.ModeID
		if mode == "" {
			mode = "3"
		}
		agg := map[string]any{"mode_id": mode, "model_item_key": m.ID, "agent_mode": strconv.Itoa(m.AgentMode)}
		if m.ProviderID != "" {
			agg["provider_id"] = m.ProviderID
		}
		option["aggregate_params"] = agg
		ext["agent_mode"] = strconv.Itoa(m.AgentMode)
	}
	local := randomHex(8)
	payload := map[string]any{
		"client_meta": map[string]any{
			"local_conversation_id": "local_" + local,
			"conversation_id":       "",
			"bot_id":                botID,
			"last_section_id":       "",
			"last_message_index":    nil,
		},
		"messages": []any{map[string]any{
			"local_message_id": newUUID(),
			"content_block":    []any{block},
			"message_status":   0,
		}},
		"option":       option,
		"user_context": []any{},
		"ext":          ext,
	}
	b, _ := json.Marshal(payload)
	return b
}

// workChat 发起豆包工作聊天，返回可解析的流（复用 CompletionStream）。
func workChat(ctx context.Context, acc Account, prompt, modelID string, effort int) (ChatStream, error) {
	cat, err := workGetCatalog(ctx, acc)
	if err != nil {
		return nil, err
	}
	m, ok := cat.Models[modelID]
	if !ok {
		// 允许用友好名匹配（自动/小额免费）
		for _, v := range cat.Models {
			if strings.Contains(v.Name, modelID) {
				m = v
				ok = true
				break
			}
		}
	}
	if !ok {
		return nil, fmt.Errorf("此账号的模型目录中找不到 %s", modelID)
	}
	u := workEndpoint("launch", acc) // 先用 launch 的 URL 基础，替换为 chat 路径
	chatURL := strings.Replace(u, workRoutes["launch"], workRoutes["chat"], 1)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, chatURL,
		bytes.NewReader(workBuildBody(prompt, cat.Bot, m, effort)))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Cookie", cookieHeader(acc))
	req.Header.Set("Origin", workOrigin)
	req.Header.Set("Referer", workOrigin+"/chat/")
	req.Header.Set("Agw-Js-Conv", "str")
	req.Header.Set("Accept", "text/event-stream, application/json")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", defaultBrowserUA)
	client := &http.Client{
		Transport:     upstreamClient.Transport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse },
		Timeout:       10 * time.Minute,
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("豆包工作聊天失败: %w", err)
	}
	if resp.StatusCode != 200 {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
		_ = resp.Body.Close()
		return nil, &UpstreamError{Status: resp.StatusCode, Message: fmt.Sprintf("豆包工作 HTTP %d: %s", resp.StatusCode, truncate(string(body), 300))}
	}
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if !strings.Contains(ct, "text/event-stream") {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 512<<10))
		_ = resp.Body.Close()
		var obj map[string]any
		if json.Unmarshal(body, &obj) == nil {
			if code := workCode(obj); code == 710022004 {
				return nil, &RiskControlError{Code: code, Message: "豆包工作要求人工验证"}
			}
		}
		return nil, &UpstreamError{Status: 200, Message: "豆包工作返回非流式响应: " + truncate(string(body), 300)}
	}
	sc := bufio.NewScanner(resp.Body)
	sc.Buffer(make([]byte, 64<<10), 8<<20)
	return &CompletionStream{resp: resp, scanner: sc, accountID: acc.ID}, nil
}

// firstWorkAccount 取第一个可用账号。
func firstWorkAccount() (Account, error) {
	accs := accountSnapshot()
	for _, a := range accs {
		if workAvailable(a) {
			return a, nil
		}
	}
	return Account{}, fmt.Errorf("没有可用的豆包账号，请先在 App 登录")
}

// handleWorkModels 返回豆包工作账号的模型目录（含「自动·小额免费」）。
func handleWorkModels(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET", "invalid_request_error")
		return
	}
	acc, err := firstWorkAccount()
	if err != nil {
		writeAPIError(w, http.StatusServiceUnavailable, err.Error(), "no_account")
		return
	}
	cat, err := workGetCatalog(r.Context(), acc)
	if err != nil {
		writeAPIError(w, http.StatusBadGateway, err.Error(), "upstream_error")
		return
	}
	models := make([]map[string]any, 0, len(cat.Models))
	for _, m := range cat.Models {
		models = append(models, map[string]any{
			"id": m.ID, "name": m.Name, "mode_id": m.ModeID,
			"agent_mode": m.AgentMode, "deep_think": m.DeepThink,
		})
	}
	writeJSON(w, map[string]any{"bot": cat.Bot, "models": models})
}

// handleWorkQuota 查询豆包工作额度（签到/邀请赠送的奖励额度在这里）。
func handleWorkQuota(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET", "invalid_request_error")
		return
	}
	acc, err := firstWorkAccount()
	if err != nil {
		writeAPIError(w, http.StatusServiceUnavailable, err.Error(), "no_account")
		return
	}
	q, err := workQuota(r.Context(), acc)
	if err != nil {
		writeAPIError(w, http.StatusBadGateway, err.Error(), "upstream_error")
		return
	}
	writeJSON(w, q)
}

// writeJSON 输出 JSON（若项目中已有同名函数则由构建选择，这里用独立名字避免冲突）。
func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(v)
}

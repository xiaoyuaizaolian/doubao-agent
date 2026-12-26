package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// RiskControlError 表示豆包的风控/限流（710022002/710022004 等），
// 这类错误不代表账号掉登录，换个账号或稍后重试即可恢复。
type RiskControlError struct {
	Code    int
	Message string
}

func (e *RiskControlError) Error() string { return e.Message }

// UpstreamError 表示豆包上游返回的业务错误（HTTP 错误、gateway-error、2005 等）。
type UpstreamError struct {
	Status  int
	Message string
}

func (e *UpstreamError) Error() string { return e.Message }

// riskCodeFromText 从错误文本里识别风控码。
func riskCodeFromText(msg string) int {
	for _, code := range []int{710022002, 710022004, 710022001, 710022003} {
		if strings.Contains(msg, strconv.Itoa(code)) {
			return code
		}
	}
	return 0
}

// asRiskError 把普通上游错误升级为风控错误（若包含风控码）。
func asRiskError(err error) error {
	if err == nil {
		return nil
	}
	if code := riskCodeFromText(err.Error()); code != 0 {
		return &RiskControlError{Code: code, Message: err.Error()}
	}
	return err
}

type SearchSource struct {
	Title   string `json:"title,omitempty"`
	URL     string `json:"url,omitempty"`
	Summary string `json:"summary,omitempty"`
	Site    string `json:"site,omitempty"`
}

type StreamDelta struct {
	Content   string
	Reasoning string
	Sources   []SearchSource
}

var errNoAccount = errors.New("没有可用的豆包账号：请先在 App 里登录豆包并保存账号")

var errStreamFinished = errors.New("stream finished")

var upstreamClient = &http.Client{
	Transport: &http.Transport{
		Proxy:                 http.ProxyFromEnvironment,
		DialContext:           dialTCPKeepAlive,
		TLSHandshakeTimeout:   20 * time.Second,
		ResponseHeaderTimeout: 180 * time.Second,
		IdleConnTimeout:       90 * time.Second,
		ExpectContinueTimeout: 2 * time.Second,
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   8,
		ForceAttemptHTTP2:     true,
	},
}

// dialTCPKeepAlive 在 TCP 层开保活，防止长时间 SSE 连接被中间链路静默掐断。
func dialTCPKeepAlive(ctx context.Context, network, addr string) (net.Conn, error) {
	c, err := dialWithFallback(ctx, network, addr)
	if err == nil {
		if tc, ok := c.(*net.TCPConn); ok {
			_ = tc.SetKeepAlive(true)
			_ = tc.SetKeepAlivePeriod(20 * time.Second)
		}
	}
	return c, err
}

func buildCompletionURL(acc Account) string {
	q := url.Values{}
	q.Set("aid", "582478")
	q.Set("real_aid", "582478")
	q.Set("device_id", acc.DeviceID)
	q.Set("tea_uuid", acc.DeviceID)
	q.Set("web_id", acc.WebID)
	q.Set("device_platform", "web")
	q.Set("language", "zh")
	q.Set("region", "CN")
	q.Set("sys_region", "CN")
	q.Set("pkg_type", "release_version")
	q.Set("version_code", "20800")
	q.Set("pc_version", "2.1.7")
	q.Set("chromium_version", "148.0.7816.0")
	q.Set("client_platform", "pc_client")
	q.Set("runtime", "web")
	q.Set("runtime_version", "3.5.4")
	q.Set("samantha_web", "1")
	q.Set("use-olympus-account", "1")
	q.Set("fp", acc.FP)
	q.Set("web_tab_id", newUUID())
	if acc.MsToken != "" {
		q.Set("msToken", acc.MsToken)
	}
	return "https://www.doubao.com/samantha/chat/completion?" + q.Encode()
}

func cookieHeader(a Account) string {
	parts := make([]string, 0, 4)
	add := func(k, v string) {
		if strings.TrimSpace(v) != "" {
			parts = append(parts, k+"="+v)
		}
	}
	add("sessionid", a.SessionID)
	add("ttwid", a.Ttwid)
	add("passport_csrf_token", a.PassportCSRFToken)
	add("msToken", a.MsToken)
	return strings.Join(parts, "; ")
}

func buildChatBody(prompt string, deepThink bool, acc Account) []byte {
	inner, _ := json.Marshal(map[string]any{"text": prompt})
	botID := acc.BotID
	if botID == "" {
		botID = defaultBotID
	}
	body := map[string]any{
		"bot_id": botID,
		"messages": []any{
			map[string]any{
				"content":      string(inner),
				"content_type": 2001,
				"attachments":  []any{},
				"references":   []any{},
			},
		},
		"completion_option": map[string]any{
			"is_regen":                 false,
			"with_suggest":             true,
			"need_create_conversation": true,
			"launch_stage":             1,
			"is_replace":               false,
			"is_delete":                false,
			"is_ai_playground":         false,
			"memory_type":              2,
			"message_from":             0,
			"use_deep_think":           deepThink,
			"use_auto_cot":             false,
			"resend_for_regen":         false,
			"enable_commerce_credit":   false,
		},
		"evaluate_option":       map[string]any{"web_ab_params": ""},
		"local_conversation_id": newUUID(),
		"local_message_id":      newUUID(),
	}
	b, _ := json.Marshal(body)
	return b
}

type UpstreamStream struct {
	resp      *http.Response
	scanner   *bufio.Scanner
	accountID string
	pending   []StreamDelta
	err       error
	done      bool
	inTokens  int
	outTokens int
}

// ChatStream 统一旧 (samantha) 与新 (chat/completion) 两条上游流。
type ChatStream interface {
	Next() (StreamDelta, error)
	Close()
}

func openStreamForModel(ctx context.Context, prompt string, spec *ModelSpec, effort int, images []incomingImage, files []incomingFile) (ChatStream, error) {
	// 图片 / 文件消息只能走 /chat/completion（工作模式模型）；旧模型自动切到豆包 2.2 Turbo
	if (len(images) > 0 || len(files) > 0) && (spec == nil || spec.Legacy) {
		if m := findModel("seed-2-2-preview"); m != nil {
			spec = m
		} else {
			for _, x := range currentModelList() {
				if !x.Legacy {
					mm := x
					spec = &mm
					break
				}
			}
		}
	}
	candidates := selectAllHealthy()
	if len(candidates) == 0 {
		// 所有账号都在冷却：也给出候选（宁可重试也不要直接失败）
		candidates = accountSnapshot()
	}
	if len(candidates) == 0 {
		return nil, errNoAccount
	}
	var lastErr error
	// 单账号内层重试预算：让单个账号自身成功率达到 99.9%+。
	// 单次 60% 成功率，重试 10 次 = 1-0.4^10 = 99.99%。
	perAccountRetry := 10
	if stability != nil {
		if r, _, _ := stability.params(); r > perAccountRetry {
			perAccountRetry = r
		}
	}
	for _, acc := range candidates {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		// 按账号健康度动态计算重试次数：目标是单账号成功率 >=99.9%
		accRetry := perAccountRetry
		if stability != nil {
			accRetry = stability.retriesForTarget(acc.ID, 0.999)
			if accRetry < perAccountRetry {
				accRetry = perAccountRetry
			}
		}
		st, err := tryAccountWithRetry(ctx, acc, prompt, spec, effort, images, files, accRetry)
		if err != nil {
			lastErr = err
			handleAccountError(acc, err)
			continue
		}
		markAccountSuccess(acc, modelIDOf(spec))
		return st, nil
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return nil, errNoAccount
}

// tryAccountWithRetry 对单个账号做内层重试：网络抖动/风控是暂时的，
// 重试同一账号即可恢复；只有明确的鉴权失效才立即放弃。
func tryAccountWithRetry(ctx context.Context, acc Account, prompt string, spec *ModelSpec, effort int,
	images []incomingImage, files []incomingFile, maxRetry int) (ChatStream, error) {
	var lastErr error
	for attempt := 0; attempt <= maxRetry; attempt++ {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if attempt > 0 && stability != nil {
			select {
			case <-ctx.Done():
				return nil, ctx.Err()
			case <-time.After(stability.backoff(attempt - 1)):
			}
		}
		st, err := tryAccountOnce(ctx, acc, prompt, spec, effort, images, files)
		if err == nil {
			return st, nil
		}
		lastErr = err
		kind := classifyError(err)
		// 鉴权失效：重试同一账号没用，立即放弃
		if kind == "auth" {
			return nil, err
		}
		// 风控：清空 msToken 后重试有效
		if kind == "risk" {
			clearAccountMsToken(acc.ID)
		}
		// 网络/风控：继续重试同一账号
	}
	return nil, lastErr
}

// tryAccountOnce 对单个账号发起一次请求（不含重试）。
func tryAccountOnce(ctx context.Context, acc Account, prompt string, spec *ModelSpec, effort int,
	images []incomingImage, files []incomingFile) (ChatStream, error) {
	if spec == nil || spec.Legacy {
		deep := spec != nil && spec.DeepThink
		return openUpstreamWithAccount(ctx, acc, prompt, deep)
	}
	var uploaded []uploadedImage
	var uploadedFiles []uploadedFile
	if len(images) > 0 || len(files) > 0 {
		for _, im := range images {
			up, uerr := uploadDoubaoImage(ctx, acc, im)
			if uerr != nil {
				return nil, uerr
			}
			uploaded = append(uploaded, *up)
		}
		for _, f := range files {
			up, uerr := uploadDoubaoFile(ctx, acc, f)
			if uerr != nil {
				return nil, uerr
			}
			uploadedFiles = append(uploadedFiles, *up)
		}
	}
	return openChatCompletionWithAccount(ctx, acc, prompt, spec, effort, uploaded, uploadedFiles)
}

// handleAccountError 统一处理账号请求失败：
// 风控 → 清空该账号 msToken（触发重新获取）+ 中等冷却，换账号重试；
// 鉴权失效 → 长冷却；普通网络错误 → 短冷却。
func handleAccountError(acc Account, err error) {
	err = asRiskError(err)
	kind := classifyError(err)
	if stability != nil {
		stability.observe(acc.ID, acc.ModelHint, kind)
	}
	if rc, ok := err.(*RiskControlError); ok {
		clearAccountMsToken(acc.ID)
		markAccountFailure(acc.ID, fmt.Errorf("风控 %d: %s", rc.Code, rc.Message))
		return
	}
	markAccountFailure(acc.ID, err)
}

func markAccountSuccess(acc Account, modelID string) {
	if stability != nil {
		stability.observe(acc.ID, modelID, "ok")
	}
	markAccountOK(acc.ID)
}

func openUpstreamStream(ctx context.Context, prompt string, deepThink bool) (*UpstreamStream, error) {
	candidates := selectAccounts(4)
	if len(candidates) == 0 {
		return nil, errNoAccount
	}
	var lastErr error
	for _, acc := range candidates {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		st, err := openUpstreamWithAccount(ctx, acc, prompt, deepThink)
		if err != nil {
			lastErr = err
			handleAccountError(acc, err)
			continue
		}
		markAccountOK(acc.ID)
		return st, nil
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return nil, errNoAccount
}

func openUpstreamWithAccount(ctx context.Context, acc Account, prompt string, deepThink bool) (*UpstreamStream, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, buildCompletionURL(acc), bytes.NewReader(buildChatBody(prompt, deepThink, acc)))
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", defaultBrowserUA)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "text/event-stream")
	req.Header.Set("Origin", "https://www.doubao.com")
	req.Header.Set("Referer", "https://www.doubao.com/chat")
	req.Header.Set("Agw-Js-Conv", "str")
	req.Header.Set("Accept-Language", "zh-CN,zh;q=0.9")
	if ck := cookieHeader(acc); ck != "" {
		req.Header.Set("Cookie", ck)
	}

	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("请求豆包上游失败: %w", err)
	}
	if resp.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
		resp.Body.Close()
		text := strings.TrimSpace(string(body))
		if text == "" {
			text = resp.Status
		}
		return nil, &UpstreamError{Status: resp.StatusCode, Message: fmt.Sprintf("豆包上游返回 HTTP %d: %s", resp.StatusCode, truncate(text, 400))}
	}

	// 检查响应头里的 msToken 轮换
	if tok := resp.Header.Get("x-ms-token"); tok != "" {
		updateAccountTokens(acc.ID, tok, "")
	}
	for _, c := range resp.Cookies() {
		if c.Name == "msToken" && c.Value != "" {
			updateAccountTokens(acc.ID, c.Value, "")
		} else if c.Name == "ttwid" && c.Value != "" {
			updateAccountTokens(acc.ID, "", c.Value)
		}
	}

	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if !strings.Contains(ct, "text/event-stream") {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 512*1024))
		resp.Body.Close()
		text := strings.TrimSpace(string(body))
		var obj map[string]any
		if json.Unmarshal([]byte(text), &obj) == nil {
			if code, ok := obj["code"]; ok {
				msg := asString(obj["msg"])
				if msg == "" {
					msg = asString(obj["message"])
				}
				return nil, &UpstreamError{Status: 200, Message: fmt.Sprintf("豆包上游错误 code=%v: %s", code, truncate(msg, 300))}
			}
		}
		return nil, &UpstreamError{Status: 200, Message: "豆包上游返回了非流式响应: " + truncate(text, 300)}
	}

	sc := bufio.NewScanner(resp.Body)
	sc.Buffer(make([]byte, 64*1024), 8*1024*1024)
	return &UpstreamStream{resp: resp, scanner: sc, accountID: acc.ID}, nil
}

func (s *UpstreamStream) Close() {
	if s != nil && s.resp != nil && s.resp.Body != nil {
		_ = s.resp.Body.Close()
	}
}

func (s *UpstreamStream) Next() (StreamDelta, error) {
	for {
		if len(s.pending) > 0 {
			d := s.pending[0]
			s.pending = s.pending[1:]
			return d, nil
		}
		if s.err != nil {
			return StreamDelta{}, s.err
		}
		if s.done {
			return StreamDelta{}, io.EOF
		}
		if err := s.readBlock(); err != nil {
			if errors.Is(err, io.EOF) || errors.Is(err, errStreamFinished) {
				s.done = true
			} else {
				s.err = err
			}
		}
	}
}

func (s *UpstreamStream) readBlock() error {
	eventName := ""
	dataLines := make([]string, 0, 2)
	for {
		if !s.scanner.Scan() {
			if err := s.scanner.Err(); err != nil {
				return err
			}
			if len(dataLines) > 0 {
				return s.parseEvent(eventName, strings.Join(dataLines, "\n"))
			}
			return io.EOF
		}
		line := strings.TrimSuffix(s.scanner.Text(), "\r")
		if line == "" {
			if len(dataLines) > 0 {
				return s.parseEvent(eventName, strings.Join(dataLines, "\n"))
			}
			eventName = ""
			continue
		}
		if strings.HasPrefix(line, ":") {
			continue
		}
		if strings.HasPrefix(line, "event:") {
			eventName = strings.TrimSpace(strings.TrimPrefix(line, "event:"))
			continue
		}
		if strings.HasPrefix(line, "data:") {
			dataLines = append(dataLines, strings.TrimSpace(strings.TrimPrefix(line, "data:")))
			continue
		}
	}
}

func (s *UpstreamStream) parseEvent(eventName, data string) error {
	data = strings.TrimSpace(data)
	if data == "" {
		return nil
	}
	if data == "[DONE]" {
		return errStreamFinished
	}
	if eventName == "gateway-error" {
		var m map[string]any
		if json.Unmarshal([]byte(data), &m) == nil {
			code := m["code"]
			msg := asString(m["message"])
			if msg == "" {
				msg = asString(m["msg"])
			}
			full := fmt.Sprintf("豆包网关错误 code=%v: %s", code, truncate(msg, 300))
			if rc := riskCodeFromText(fmt.Sprint(code) + " " + msg); rc != 0 {
				return &RiskControlError{Code: rc, Message: full}
			}
			return &UpstreamError{Status: 200, Message: full}
		}
		return &UpstreamError{Status: 200, Message: "豆包网关错误: " + truncate(data, 300)}
	}
	if eventName != "" && eventName != "message" && eventName != "json" {
		return nil
	}
	var raw map[string]any
	if err := json.Unmarshal([]byte(data), &raw); err != nil {
		return nil
	}
	scanUsageNumbers(raw, &s.inTokens, &s.outTokens)
	et := asInt(raw["event_type"])
	if et == 2005 {
		full := "豆包上游错误: " + truncate(data, 400)
		if rc := riskCodeFromText(data); rc != 0 {
			return &RiskControlError{Code: rc, Message: full}
		}
		return &UpstreamError{Status: 200, Message: full}
	}
	eventData := asMap(raw["event_data"])
	if eventData == nil {
		eventData = raw
	}
	msg := asMap(eventData["message"])
	if msg == nil {
		msg = asMap(raw["message"])
	}
	ct := 0
	var content map[string]any
	if msg != nil {
		ct = asInt(msg["content_type"])
		content = asMap(msg["content"])
	}
	if ct != 0 && content != nil {
		switch ct {
		case 2001, 2003, 10000:
			if t := asString(content["text"]); t != "" {
				s.pending = append(s.pending, StreamDelta{Content: t})
			}
		case 2008:
			if t := asString(content["think"]); t != "" {
				s.pending = append(s.pending, StreamDelta{Reasoning: t})
			}
			if t := asString(content["text"]); t != "" {
				s.pending = append(s.pending, StreamDelta{Content: t})
			}
		case 10040:
			t := asString(content["think"])
			if t == "" {
				t = asString(content["finish_title"])
			}
			if t == "" {
				t = asString(content["title"])
			}
			if t == "" {
				t = asString(content["text"])
			}
			if t != "" {
				s.pending = append(s.pending, StreamDelta{Reasoning: t})
			}
		}
	}
	if et == 2003 {
		return errStreamFinished
	}
	return nil
}

func asMap(v any) map[string]any {
	switch t := v.(type) {
	case map[string]any:
		return t
	case string:
		var m map[string]any
		if json.Unmarshal([]byte(t), &m) == nil {
			return m
		}
	}
	return nil
}

func asString(v any) string {
	if s, ok := v.(string); ok {
		return s
	}
	return ""
}

func asInt(v any) int {
	if f, ok := v.(float64); ok {
		return int(f)
	}
	return 0
}

func truncate(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n]) + "…"
}

func (s *UpstreamStream) usageTokens() (int, int) {
	return s.inTokens, s.outTokens
}

// scanUsageNumbers 递归查找响应里的 token 用量字段。
func scanUsageNumbers(v any, in, out *int) {
	switch t := v.(type) {
	case map[string]any:
		for k, val := range t {
			switch k {
			case "input_tokens", "prompt_tokens":
				if f, ok := val.(float64); ok && f > 0 {
					*in = int(f)
				}
			case "output_tokens", "completion_tokens":
				if f, ok := val.(float64); ok && f > 0 {
					*out = int(f)
				}
			}
			scanUsageNumbers(val, in, out)
		}
	case []any:
		for _, x := range t {
			scanUsageNumbers(x, in, out)
		}
	}
}

// modelIDOf 返回模型 ID（用于稳定性学习）。
func modelIDOf(spec *ModelSpec) string {
	if spec == nil {
		return "unknown"
	}
	return spec.ID
}

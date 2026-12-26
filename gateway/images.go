package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

type generatedImage struct {
	URL    string
	Width  int
	Height int
}

func buildGenerateImageBody(prompt, ratio, refURI string) []byte {
	content := map[string]any{"text": prompt}
	if ratio != "" {
		content["ratio"] = ratio
	}
	inner, _ := json.Marshal(content)
	attachments := []any{}
	if refURI != "" {
		attachments = []any{map[string]any{
			"type": "image", "key": refURI,
			"extra": map[string]any{"refer_types": "overall"},
		}}
	}
	msg := map[string]any{
		"content":      string(inner),
		"content_type": 2009,
		"attachments":  attachments,
		"references":   []any{},
		"skill": map[string]any{
			"skill_type": 3, "skill_type_no_default": 3,
			"skill_id": "3", "skill_id_no_default": "3",
		},
	}
	body := map[string]any{
		"messages": []any{msg},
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
			"use_deep_think":           false,
			"use_auto_cot":             false,
			"resend_for_regen":         false,
			"enable_commerce_credit":   false,
			"action_bar_skill_id":      3,
		},
		"evaluate_option":       map[string]any{"web_ab_params": ""},
		"local_conversation_id": newUUID(),
		"local_message_id":      newUUID(),
	}
	b, _ := json.Marshal(body)
	return b
}

func generateDoubaoImage(ctx context.Context, acc Account, prompt, ratio, refURI string) ([]generatedImage, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, buildCompletionURL(acc),
		bytes.NewReader(buildGenerateImageBody(prompt, ratio, refURI)))
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", defaultBrowserUA)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "text/event-stream")
	req.Header.Set("Origin", "https://www.doubao.com")
	req.Header.Set("Referer", "https://www.doubao.com/chat")
	req.Header.Set("Agw-Js-Conv", "str")
	if acc.PassportCSRFToken != "" {
		req.Header.Set("x-tt-passport-csrf-token", acc.PassportCSRFToken)
	}
	if ck := cookieHeader(acc); ck != "" {
		req.Header.Set("Cookie", ck)
	}
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("图片生成请求失败: %w", err)
	}
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	_ = resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, &UpstreamError{Status: resp.StatusCode, Message: fmt.Sprintf("图片生成失败 HTTP %d: %s", resp.StatusCode, truncate(string(raw), 300))}
	}
	text := string(raw)
	images := make([]generatedImage, 0)
	for _, block := range strings.Split(text, "\n\n") {
		block = strings.TrimSpace(block)
		if block == "" {
			continue
		}
		dataStr := ""
		for _, line := range strings.Split(block, "\n") {
			line = strings.TrimSpace(line)
			if strings.HasPrefix(line, "data:") {
				dataStr = strings.TrimSpace(strings.TrimPrefix(line, "data:"))
			}
		}
		if dataStr == "" || dataStr == "[DONE]" {
			continue
		}
		var ev map[string]any
		if json.Unmarshal([]byte(dataStr), &ev) != nil {
			continue
		}
		et := asInt(ev["event_type"])
		if et == 2005 {
			return nil, &UpstreamError{Status: 200, Message: "图片生成失败: " + truncate(dataStr, 300)}
		}
		if et != 2001 {
			continue
		}
		ed := asMap(ev["event_data"])
		if ed == nil {
			continue
		}
		msg := asMap(ed["message"])
		if msg == nil || asInt(msg["content_type"]) != 2010 {
			continue
		}
		content := asMap(msg["content"])
		if content == nil {
			continue
		}
		arr, _ := content["data"].([]any)
		for _, it := range arr {
			im := asMap(it)
			if im == nil {
				continue
			}
			ori := asMap(im["image_ori"])
			rawIm := asMap(im["image_raw"])
			thumb := asMap(im["image_thumb"])
			u := ""
			if ori != nil {
				u = asString(ori["url"])
			}
			if u == "" && rawIm != nil {
				u = asString(rawIm["url"])
			}
			if u == "" && thumb != nil {
				u = asString(thumb["url"])
			}
			if u == "" {
				continue
			}
			w, h := 0, 0
			if ori != nil {
				w = asInt(ori["width"])
				h = asInt(ori["height"])
			}
			images = append(images, generatedImage{URL: u, Width: w, Height: h})
		}
	}
	if len(images) == 0 {
		return nil, &UpstreamError{Status: 200, Message: "图片生成未返回图片: " + truncate(text, 300)}
	}
	return images, nil
}

func ratioFromSize(size string) string {
	s := strings.ToLower(strings.TrimSpace(size))
	if strings.Contains(s, ":") {
		return s
	}
	switch s {
	case "1024x1024", "512x512", "2048x2048":
		return "1:1"
	case "1792x1024", "1536x1024", "1280x720":
		return "16:9"
	case "1024x1792", "1024x1536", "720x1280":
		return "9:16"
	case "1024x768", "1280x960":
		return "4:3"
	case "768x1024", "960x1280":
		return "3:4"
	}
	return "1:1"
}

func downloadImageB64(rawurl string) string {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawurl, nil)
	if err != nil {
		return ""
	}
	req.Header.Set("User-Agent", defaultBrowserUA)
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return ""
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, 20<<20))
	if err != nil || len(data) == 0 {
		return ""
	}
	return base64.StdEncoding.EncodeToString(data)
}

func handleImages(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 POST", "invalid_request_error")
		return
	}
	var req struct {
		Model          string `json:"model"`
		Prompt         string `json:"prompt"`
		Size           string `json:"size"`
		N              int    `json:"n"`
		ResponseFormat string `json:"response_format"`
		Image          string `json:"image"`
		ImageName      string `json:"image_name"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil {
		writeAPIError(w, http.StatusBadRequest, "请求体不是有效的 JSON", "invalid_request_error")
		return
	}
	if strings.TrimSpace(req.Prompt) == "" {
		writeAPIError(w, http.StatusBadRequest, "prompt 不能为空", "invalid_request_error")
		return
	}
	if req.N <= 0 || req.N > 4 {
		req.N = 1
	}
	ratio := ratioFromSize(req.Size)
	var refImg *incomingImage
	if strings.HasPrefix(req.Image, "data:") {
		if im, ok := decodeImageDataURL(req.Image); ok {
			if strings.TrimSpace(req.ImageName) != "" {
				im.Name = strings.TrimSpace(req.ImageName)
			}
			refImg = &im
		}
	}
	accounts := selectAccounts(4)
	if len(accounts) == 0 {
		writeAPIError(w, http.StatusServiceUnavailable, errNoAccount.Error(), "no_account")
		return
	}
	var images []generatedImage
	var lastErr error
	for _, acc := range accounts {
		ctx, cancel := context.WithTimeout(r.Context(), 180*time.Second)
		refURI := ""
		if refImg != nil {
			if up, uerr := uploadDoubaoImage(ctx, acc, *refImg); uerr == nil {
				refURI = up.URI
			}
		}
		imgs, err := generateDoubaoImage(ctx, acc, req.Prompt, ratio, refURI)
		if err != nil && refURI != "" {
			// 参考图不被接受时回退成纯文生图
			imgs, err = generateDoubaoImage(ctx, acc, req.Prompt, ratio, "")
		}
		cancel()
		if err != nil {
			lastErr = err
			markAccountFailure(acc.ID, err)
			continue
		}
		markAccountOK(acc.ID)
		images = imgs
		break
	}
	if len(images) == 0 {
		msg := "图片生成失败"
		if lastErr != nil {
			msg = lastErr.Error()
		}
		writeAPIError(w, http.StatusBadGateway, msg, "upstream_error")
		return
	}
	items := make([]map[string]any, 0, req.N)
	for i, im := range images {
		if i >= req.N {
			break
		}
		if strings.EqualFold(req.ResponseFormat, "b64_json") {
			if b64 := downloadImageB64(im.URL); b64 != "" {
				items = append(items, map[string]any{"b64_json": b64})
				continue
			}
		}
		items = append(items, map[string]any{"url": im.URL})
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"created": time.Now().Unix(),
		"model":   req.Model,
		"data":    items,
	})
}

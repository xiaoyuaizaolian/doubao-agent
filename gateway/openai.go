package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

type apiMessage struct {
	Role    string `json:"role"`
	Content any    `json:"content"`
}

type chatRequest struct {
	Model           string       `json:"model"`
	Messages        []apiMessage `json:"messages"`
	Stream          bool         `json:"stream"`
	ReasoningEffort int          `json:"reasoning_effort"`
	WebSearch       bool         `json:"web_search"`
}

func decodeImageDataURL(u string) (incomingImage, bool) {
	if !strings.HasPrefix(u, "data:") {
		return incomingImage{}, false
	}
	idx := strings.Index(u, ",")
	if idx < 0 {
		return incomingImage{}, false
	}
	meta := u[5:idx]
	b64 := u[idx+1:]
	mime := strings.Split(meta, ";")[0]
	if !strings.HasPrefix(mime, "image/") {
		return incomingImage{}, false
	}
	data, err := base64.StdEncoding.DecodeString(b64)
	if err != nil || len(data) == 0 || len(data) > 8<<20 {
		return incomingImage{}, false
	}
	format := strings.TrimPrefix(mime, "image/")
	if format == "jpeg" {
		format = "jpg"
	}
	if format == "" {
		format = "png"
	}
	return incomingImage{Name: "image." + format, Mime: mime, Format: format, Data: data}, true
}

func decodeFileDataURL(name, dataURL string) (incomingFile, bool) {
	if !strings.HasPrefix(dataURL, "data:") {
		return incomingFile{}, false
	}
	idx := strings.Index(dataURL, ",")
	if idx < 0 {
		return incomingFile{}, false
	}
	meta := dataURL[5:idx]
	mime := strings.Split(meta, ";")[0]
	b64 := dataURL[idx+1:]
	data, err := base64.StdEncoding.DecodeString(b64)
	if err != nil || len(data) == 0 || len(data) > 16<<20 {
		return incomingFile{}, false
	}
	if name == "" {
		name = "file"
	}
	ext := ""
	if i := strings.LastIndex(name, "."); i >= 0 && i < len(name)-1 {
		ext = strings.ToLower(name[i+1:])
	}
	if ext == "" {
		switch mime {
		case "application/pdf":
			ext = "pdf"
		case "text/plain":
			ext = "txt"
		case "text/csv":
			ext = "csv"
		case "text/markdown":
			ext = "md"
		case "application/json":
			ext = "json"
		default:
			ext = "txt"
		}
	}
	if len(ext) > 8 {
		ext = "txt"
	}
	return incomingFile{Name: name, Ext: ext, Mime: mime, Data: data}, true
}

func parseMessageContent(v any) (string, []incomingImage, []incomingFile) {
	switch t := v.(type) {
	case string:
		return t, nil, nil
	case []any:
		var b strings.Builder
		var imgs []incomingImage
		var files []incomingFile
		for _, p := range t {
			m, ok := p.(map[string]any)
			if !ok {
				if s, ok := p.(string); ok {
					b.WriteString(s)
				}
				continue
			}
			typ := asString(m["type"])
			switch typ {
			case "text", "input_text":
				b.WriteString(asString(m["text"]))
			case "image_url":
				u := ""
				switch x := m["image_url"].(type) {
				case string:
					u = x
				case map[string]any:
					u = asString(x["url"])
				}
				if img, ok := decodeImageDataURL(u); ok {
					imgs = append(imgs, img)
				}
			case "file", "input_file":
				var fm map[string]any
				if typ == "input_file" {
					fm = asMap(m["input_file"])
				} else {
					fm = asMap(m["file"])
					if fm == nil {
						fm = m
					}
				}
				if fm == nil {
					continue
				}
				name := asString(fm["name"])
				if name == "" {
					name = asString(fm["filename"])
				}
				dataURL := asString(fm["data"])
				if dataURL == "" {
					dataURL = asString(fm["file_data"])
				}
				if f, ok := decodeFileDataURL(name, dataURL); ok {
					files = append(files, f)
				}
			}
		}
		return b.String(), imgs, files
	case nil:
		return "", nil, nil
	default:
		b, _ := json.Marshal(t)
		return string(b), nil, nil
	}
}

func buildPrompt(msgs []apiMessage) (string, []incomingImage, []incomingFile, error) {
	if len(msgs) == 0 {
		return "", nil, nil, errors.New("messages 不能为空")
	}
	parts := make([]string, 0, len(msgs))
	allImages := make([]incomingImage, 0)
	allFiles := make([]incomingFile, 0)
	for _, m := range msgs {
		text, imgs, files := parseMessageContent(m.Content)
		allImages = append(allImages, imgs...)
		allFiles = append(allFiles, files...)
		c := strings.TrimSpace(text)
		if c == "" && len(imgs) == 0 && len(files) == 0 {
			continue
		}
		if len(msgs) == 1 {
			return c, allImages, allFiles, nil
		}
		role := strings.TrimSpace(m.Role)
		if role == "" {
			role = "user"
		}
		parts = append(parts, "["+role+"]\n"+c)
	}
	if len(parts) == 0 {
		if len(allImages) > 0 || len(allFiles) > 0 {
			return "", allImages, allFiles, nil
		}
		return "", nil, nil, errors.New("messages 内容为空")
	}
	return strings.Join(parts, "\n\n"), allImages, allFiles, nil
}

func writeAPIError(w http.ResponseWriter, status int, msg, typ string) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"error": map[string]any{"message": msg, "type": typ},
	})
}

func handleModels(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET", "invalid_request_error")
		return
	}
	if r.URL.Query().Get("refresh") == "1" {
		ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
		_ = refreshLiveModels(ctx)
		cancel()
	} else {
		ensureFreshModels()
	}
	data := []any{}
	created := time.Now().Unix()
	for _, m := range currentModelList() {
		item := map[string]any{
			"id": m.ID, "object": "model", "created": created, "owned_by": m.Provider, "name": m.Name,
		}
		if v, ok := m.Extra["total_window_size"]; ok {
			switch tv := v.(type) {
			case string:
				if tv != "" {
					item["context_window"] = tv
				}
			case float64:
				item["context_window"] = fmt.Sprintf("%.0f", tv)
			}
		}
		if len(m.EffortOptions) > 0 {
			item["reasoning_effort"] = map[string]any{
				"default": m.EffortDefault,
				"options": m.EffortOptions,
			}
		}
		data = append(data, item)
	}
	// 豆包工作线路（开启积分扣费，使用工作额度池；自动档小额免费）
	data = append(data,
		map[string]any{"id": "work:auto", "object": "model", "created": created,
			"owned_by": "doubao-work", "name": "豆包工作·自动（小额免费）", "context_window": "256000"},
		map[string]any{"id": "work:default", "object": "model", "created": created,
			"owned_by": "doubao-work", "name": "豆包工作·默认模型", "context_window": "256000"},
	)
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(map[string]any{"object": "list", "data": data})
}

func handleChat(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 POST", "invalid_request_error")
		return
	}
	var req chatRequest
	if err := json.NewDecoder(io.LimitReader(r.Body, 4<<20)).Decode(&req); err != nil {
		writeAPIError(w, http.StatusBadRequest, "请求体不是有效的 JSON", "invalid_request_error")
		return
	}
	model := strings.TrimSpace(req.Model)
	if model == "" {
		model = "doubao-pro"
	}
	prompt, images, files, err := buildPrompt(req.Messages)
	if err != nil {
		writeAPIError(w, http.StatusBadRequest, err.Error(), "invalid_request_error")
		return
	}
	if req.WebSearch && strings.TrimSpace(prompt) != "" {
		prompt = "【请先联网搜索最新信息，再回答问题，并在回答中注明来源】\n" + prompt
	}
	spec := findModel(model)
	if spec == nil {
		spec = findModel("doubao-pro")
	}
	ctx := r.Context()

	var stream ChatStream
	if strings.HasPrefix(model, "work:") {
		// 豆包工作线路：开启积分扣费，使用工作额度池（含签到/邀请赠送额度）。
		workModelID := strings.TrimPrefix(model, "work:")
		accs := selectAllHealthy()
		if len(accs) == 0 {
			accs = accountSnapshot()
		}
		if len(accs) == 0 {
			writeAPIError(w, http.StatusServiceUnavailable, errNoAccount.Error(), "no_account")
			return
		}
		var lastErr error
		for _, acc := range accs {
			st, e := workChat(ctx, acc, prompt, workModelID, req.ReasoningEffort)
			if e == nil {
				stream = st
				markAccountOK(acc.ID)
				break
			}
			lastErr = e
			handleAccountError(acc, e)
		}
		if stream == nil {
			if lastErr != nil {
				writeAPIError(w, http.StatusBadGateway, lastErr.Error(), "upstream_error")
			} else {
				writeAPIError(w, http.StatusServiceUnavailable, errNoAccount.Error(), "no_account")
			}
			return
		}
	} else {
		s, e := openStreamForModel(ctx, prompt, spec, req.ReasoningEffort, images, files)
		if e != nil {
			if ctx.Err() != nil {
				return
			}
			status := http.StatusBadGateway
			typ := "upstream_error"
			if errors.Is(e, errNoAccount) {
				status = http.StatusServiceUnavailable
				typ = "no_account"
			}
			writeAPIError(w, status, e.Error(), typ)
			return
		}
		stream = s
	}
	defer stream.Close()
	startedAt := time.Now()
	defer func() {
		in, out := 0, 0
		if u, ok := stream.(interface{ usageTokens() (int, int) }); ok {
			in, out = u.usageTokens()
		}
		recordUsage(model, in, out, time.Since(startedAt).Milliseconds())
	}()

	id := "chatcmpl-" + randomHex(12)
	created := time.Now().Unix()

	if !req.Stream {
		var content, reasoning strings.Builder
		sources := make([]SearchSource, 0)
		seenSources := map[string]bool{}
		for {
			d, e := stream.Next()
			if e == io.EOF {
				break
			}
			if e != nil {
				writeAPIError(w, http.StatusBadGateway, e.Error(), "upstream_error")
				return
			}
			content.WriteString(d.Content)
			reasoning.WriteString(d.Reasoning)
			for _, src := range d.Sources {
				key := src.URL
				if key == "" {
					key = src.Title
				}
				if key == "" || seenSources[key] {
					continue
				}
				seenSources[key] = true
				sources = append(sources, src)
			}
		}
		msg := map[string]any{"role": "assistant", "content": content.String()}
		if reasoning.Len() > 0 {
			msg["reasoning_content"] = reasoning.String()
		}
		resp := map[string]any{
			"id":      id,
			"object":  "chat.completion",
			"created": created,
			"model":   model,
			"choices": []any{
				map[string]any{"index": 0, "message": msg, "finish_reason": "stop"},
			},
			"usage": map[string]any{"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
		}
		if len(sources) > 0 {
			resp["sources"] = sources
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(resp)
		return
	}

	w.Header().Set("Content-Type", "text/event-stream; charset=utf-8")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	flusher, _ := w.(http.Flusher)

	send := func(v any) bool {
		b, err := json.Marshal(v)
		if err != nil {
			return false
		}
		if _, err := fmt.Fprintf(w, "data: %s\n\n", b); err != nil {
			return false
		}
		if flusher != nil {
			flusher.Flush()
		}
		return true
	}
	chunk := func(delta map[string]any, finish any) map[string]any {
		return map[string]any{
			"id": id, "object": "chat.completion.chunk", "created": created, "model": model,
			"choices": []any{map[string]any{"index": 0, "delta": delta, "finish_reason": finish}},
		}
	}
	sourcesSent := map[string]bool{}

	for {
		d, e := stream.Next()
		if e == io.EOF {
			break
		}
		if e != nil {
			send(map[string]any{"error": map[string]any{"message": e.Error(), "type": "upstream_error"}})
			fmt.Fprint(w, "data: [DONE]\n\n")
			if flusher != nil {
				flusher.Flush()
			}
			return
		}
		if d.Reasoning != "" {
			if !send(chunk(map[string]any{"reasoning_content": d.Reasoning}, nil)) {
				return
			}
		}
		if d.Content != "" {
			if !send(chunk(map[string]any{"content": d.Content}, nil)) {
				return
			}
		}
		if len(d.Sources) > 0 {
			fresh := make([]SearchSource, 0, len(d.Sources))
			for _, src := range d.Sources {
				key := src.URL
				if key == "" {
					key = src.Title
				}
				if key == "" || sourcesSent[key] {
					continue
				}
				sourcesSent[key] = true
				fresh = append(fresh, src)
			}
			if len(fresh) > 0 {
				_ = send(map[string]any{
					"id": id, "object": "chat.completion.chunk", "created": created, "model": model,
					"choices": []any{}, "sources": fresh,
				})
			}
		}
	}
	send(chunk(map[string]any{}, "stop"))
	fmt.Fprint(w, "data: [DONE]\n\n")
	if flusher != nil {
		flusher.Flush()
	}
}

func handleAccounts(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		list := accountStatusList()
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(map[string]any{"count": len(list), "accounts": list})
	case http.MethodPost:
		body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
		if err != nil {
			writeAPIError(w, http.StatusBadRequest, "读取请求体失败", "invalid_request_error")
			return
		}
		var list []Account
		var one Account
		if err := json.Unmarshal(body, &one); err == nil && strings.TrimSpace(one.SessionID) != "" {
			list = append(list, one)
		} else if err := json.Unmarshal(body, &list); err == nil && len(list) > 0 {
			// ok
		} else {
			var wrap struct {
				Account  *Account  `json:"account"`
				Accounts []Account `json:"accounts"`
			}
			if err := json.Unmarshal(body, &wrap); err == nil {
				if wrap.Account != nil {
					list = append(list, *wrap.Account)
				}
				list = append(list, wrap.Accounts...)
			}
		}
		if len(list) == 0 {
			writeAPIError(w, http.StatusBadRequest, "缺少 sessionid", "invalid_request_error")
			return
		}
		ids := make([]string, 0, len(list))
		var count int
		for _, a := range list {
			saved, n, err := upsertAccount(a)
			if err != nil {
				writeAPIError(w, http.StatusBadRequest, err.Error(), "invalid_request_error")
				return
			}
			ids = append(ids, saved.ID)
			count = n
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "id": ids[0], "ids": ids, "count": count})
	case http.MethodDelete:
		id := strings.TrimSpace(r.URL.Query().Get("id"))
		sid := strings.TrimSpace(r.URL.Query().Get("sessionid"))
		if id == "" && sid == "" {
			body, _ := io.ReadAll(io.LimitReader(r.Body, 64*1024))
			var obj struct {
				ID        string `json:"id"`
				SessionID string `json:"sessionid"`
			}
			if json.Unmarshal(body, &obj) == nil {
				id = strings.TrimSpace(obj.ID)
				sid = strings.TrimSpace(obj.SessionID)
			}
		}
		if id == "" && sid == "" {
			writeAPIError(w, http.StatusBadRequest, "需要 id 或 sessionid", "invalid_request_error")
			return
		}
		count := deleteAccount(id, sid)
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "count": count})
	default:
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET / POST / DELETE", "invalid_request_error")
	}
}

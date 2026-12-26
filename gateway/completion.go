package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
)

const completionBotID = "7338286299411103781"

func buildChatCompletionURL(acc Account) string {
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
	return "https://www.doubao.com/chat/completion?" + q.Encode()
}

func buildChatCompletionBody(prompt string, acc Account, spec *ModelSpec, effort int, images []uploadedImage, files []uploadedFile) []byte {
	convID := "local_" + randomHex(8)
	blocks := make([]any, 0, len(images)+len(files)+2)
	if len(files) > 0 {
		atts := make([]any, 0, len(files))
		for _, f := range files {
			atts = append(atts, map[string]any{
				"type":       3,
				"identifier": newUUID(),
				"file": map[string]any{
					"uri": f.URI, "url": "", "file_type": 0, "name": f.Name, "size": f.Size,
				},
				"parse_state":   1,
				"review_state":  1,
				"upload_status": 1,
				"progress":      100,
				"src":           "",
			})
		}
		blocks = append(blocks, map[string]any{
			"block_type": 10052,
			"content": map[string]any{
				"attachment_block": map[string]any{"attachments": atts},
				"pc_event_block":   "",
			},
			"block_id":      newUUID(),
			"parent_id":     "",
			"meta_info":     []any{},
			"append_fields": []any{},
		})
	}
	for _, im := range images {
		blocks = append(blocks, map[string]any{
			"block_type": 10052,
			"content": map[string]any{
				"attachment_block": map[string]any{
					"attachments": []any{
						map[string]any{
							"type":       1,
							"identifier": newUUID(),
							"image": map[string]any{
								"name": im.Name,
								"uri":  im.URI,
								"image_ori": map[string]any{
									"url":         im.CDNURL,
									"width":       64,
									"height":      64,
									"format":      im.Format,
									"url_formats": map[string]any{},
								},
							},
							"parse_state":  0,
							"review_state": 0,
						},
					},
				},
				"pc_event_block": "",
			},
			"block_id":      newUUID(),
			"parent_id":     "",
			"meta_info":     []any{},
			"append_fields": []any{},
			"is_finish":     true,
			"patch_type":    2,
		})
	}
	blocks = append(blocks, map[string]any{
		"block_type": 10000,
		"content": map[string]any{
			"text_block": map[string]any{
				"text":          prompt,
				"icon_url":      "",
				"icon_url_dark": "",
				"summary":       "",
			},
			"pc_event_block": "",
		},
		"block_id":      newUUID(),
		"parent_id":     "",
		"meta_info":     []any{},
		"append_fields": []any{},
		"is_finish":     true,
		"patch_type":    2,
	})
	modelConfig := map[string]any{
		"model_item_key": spec.Key,
	}
	if len(spec.Extra) > 0 {
		modelConfig["model_extra_params"] = spec.Extra
	}
	initExt := map[string]any{"model_item_key": spec.Key}
	effortStr := ""
	if effort > 0 {
		modelConfig["reasoning_effort"] = effort
		effortStr = fmt.Sprintf("%d", effort)
		initExt["reasoning_effort"] = effortStr
	}
	opt := map[string]any{
		"send_message_scene":       "",
		"create_time_ms":           0,
		"collect_id":               "",
		"is_audio":                 false,
		"answer_with_suggest":      true,
		"tts_switch":               false,
		"need_deep_think":          0,
		"click_clear_context":      false,
		"from_suggest":             false,
		"is_regen":                 false,
		"is_replace":               false,
		"disable_sse_cache":        false,
		"select_text_action":       "",
		"resend_for_regen":         false,
		"scene_type":               0,
		"unique_key":               newUUID(),
		"start_seq":                0,
		"need_create_conversation": true,
		"conversation_init_option": map[string]any{
			"need_ack_conversation": true,
		},
		"regen_query_id":       []any{},
		"edit_query_id":        []any{},
		"regen_instruction":    "",
		"no_replace_for_regen": false,
		"message_from":         0,
		"shared_app_name":      "",
		"action_bar_skill_id":  0,
		"sse_recv_event_options": map[string]any{
			"support_chunk_delta": true,
		},
		"is_ai_playground":      false,
		"agent_mode":            spec.AgentMode,
		"conversation_mode":     spec.Mode,
		"conversation_init_ext": initExt,
		"model_config":          modelConfig,
		"aggregate_params": map[string]any{
			"conversation_mode": fmt.Sprintf("%d", spec.Mode),
			"mode_id":           "",
			"model_item_key":    spec.Key,
			"agent_mode":        fmt.Sprintf("%d", spec.AgentMode),
			"reasoning_effort":  effortStr,
			"provider_id":       "",
		},
	}
	payload := map[string]any{
		"client_meta": map[string]any{
			"local_conversation_id": convID,
			"conversation_id":       "",
			"bot_id":                completionBotID,
			"last_section_id":       "",
			"last_message_index":    0,
			"local_permissions":     []any{},
		},
		"messages": []any{
			map[string]any{
				"local_message_id": newUUID(),
				"content_block":    blocks,
				"message_status":   0,
			},
		},
		"option":       opt,
		"chat_ability": map[string]any{},
		"ext": map[string]any{
			"use_deep_think":                "0",
			"fp":                            acc.FP,
			"use_submit_pipeline":           "1",
			"commerce_credit_config_enable": "0",
			"sub_conv_firstmet_type":        "1",
		},
	}
	b, _ := json.Marshal(payload)
	return b
}

type CompletionStream struct {
	resp          *http.Response
	scanner       *bufio.Scanner
	accountID     string
	pending       []StreamDelta
	err           error
	done          bool
	thinkingCount int
	inThinking    bool
	inTokens      int
	outTokens     int
}

func openChatCompletionWithAccount(ctx context.Context, acc Account, prompt string, spec *ModelSpec, effort int, images []uploadedImage, files []uploadedFile) (*CompletionStream, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, buildChatCompletionURL(acc),
		bytes.NewReader(buildChatCompletionBody(prompt, acc, spec, effort, images, files)))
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
	if acc.PassportCSRFToken != "" {
		req.Header.Set("x-tt-passport-csrf-token", acc.PassportCSRFToken)
	}
	if ck := cookieHeader(acc); ck != "" {
		req.Header.Set("Cookie", ck)
	}
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("请求豆包上游失败: %w", err)
	}
	if resp.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
		_ = resp.Body.Close()
		text := strings.TrimSpace(string(body))
		if text == "" {
			text = resp.Status
		}
		return nil, &UpstreamError{Status: resp.StatusCode, Message: fmt.Sprintf("豆包上游返回 HTTP %d: %s", resp.StatusCode, truncate(text, 400))}
	}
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
		_ = resp.Body.Close()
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
	return &CompletionStream{resp: resp, scanner: sc, accountID: acc.ID}, nil
}

func (s *CompletionStream) Close() {
	if s != nil && s.resp != nil && s.resp.Body != nil {
		_ = s.resp.Body.Close()
	}
}

func (s *CompletionStream) Next() (StreamDelta, error) {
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

func (s *CompletionStream) readBlock() error {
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

func (s *CompletionStream) emit(t string) {
	if s.inThinking {
		s.pending = append(s.pending, StreamDelta{Reasoning: t})
	} else {
		s.pending = append(s.pending, StreamDelta{Content: t})
	}
}

func extractCompletionBlocks(raw map[string]any) []map[string]any {
	out := make([]map[string]any, 0, 2)
	add := func(v any) {
		arr, ok := v.([]any)
		if !ok {
			return
		}
		for _, x := range arr {
			if m := asMap(x); m != nil {
				out = append(out, m)
			}
		}
	}
	if c := asMap(raw["content"]); c != nil {
		add(c["content_block"])
	}
	if pops, ok := raw["patch_op"].([]any); ok {
		for _, p := range pops {
			pm := asMap(p)
			if pm == nil {
				continue
			}
			if pv := asMap(pm["patch_value"]); pv != nil {
				add(pv["content_block"])
			}
		}
	}
	return out
}

func (s *CompletionStream) parseEvent(eventName, data string) error {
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
			return &UpstreamError{Status: 200, Message: fmt.Sprintf("豆包网关错误 code=%v: %s", m["code"], truncate(asString(m["message"]), 300))}
		}
		return &UpstreamError{Status: 200, Message: "豆包网关错误: " + truncate(data, 300)}
	}
	var raw map[string]any
	if err := json.Unmarshal([]byte(data), &raw); err != nil {
		return nil
	}
	scanUsageNumbers(raw, &s.inTokens, &s.outTokens)
	if eventName == "SSE_ACK" {
		return nil
	}
	if eventName == "STREAM_ERROR" || raw["error_code"] != nil {
		code := asInt(raw["error_code"])
		msg := asString(raw["error_msg"])
		if code != 0 || msg != "" {
			return &UpstreamError{Status: 200, Message: fmt.Sprintf("豆包上游错误 code=%v: %s", code, msg)}
		}
	}
	if t, ok := raw["text"].(string); ok && t != "" {
		s.emit(t)
		return nil
	}
	for _, cb := range extractCompletionBlocks(raw) {
		bt := asInt(cb["block_type"])
		content := asMap(cb["content"])
		switch bt {
		case 10040:
			s.thinkingCount++
			s.inThinking = s.thinkingCount == 1
		case 10025:
			if content != nil {
				sq := asMap(content["search_query_result_block"])
				if sq == nil {
					sq = asMap(content["search_result_block"])
				}
				if sq != nil {
					results, _ := sq["results"].([]any)
					srcs := make([]SearchSource, 0, len(results))
					for _, r := range results {
						rm := asMap(r)
						if rm == nil {
							continue
						}
						tc := asMap(rm["text_card"])
						if tc == nil {
							continue
						}
						u := asString(tc["url"])
						title := asString(tc["title"])
						if u == "" && title == "" {
							continue
						}
						srcs = append(srcs, SearchSource{
							Title: title, URL: u,
							Summary: asString(tc["summary"]), Site: asString(tc["source_name"]),
						})
					}
					if len(srcs) > 0 {
						s.pending = append(s.pending, StreamDelta{Sources: srcs})
					}
				}
			}
		case 10000:
			if content != nil {
				if tb := asMap(content["text_block"]); tb != nil {
					if t := asString(tb["text"]); t != "" {
						s.emit(t)
					}
				}
			}
		}
	}
	if pops, ok := raw["patch_op"].([]any); ok {
		for _, p := range pops {
			pm := asMap(p)
			if pm == nil {
				continue
			}
			pv := asMap(pm["patch_value"])
			if pv == nil {
				continue
			}
			if cs, ok := pv["content"].(string); ok && cs != "" {
				var cobj map[string]any
				if json.Unmarshal([]byte(cs), &cobj) == nil {
					if t := asString(cobj["text"]); t != "" {
						s.emit(t)
					}
				}
			}
		}
	}
	return nil
}

func (s *CompletionStream) usageTokens() (int, int) {
	return s.inTokens, s.outTokens
}

package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"net/textproto"
	"strings"
)

type incomingImage struct {
	Name   string
	Mime   string
	Format string
	Data   []byte
}

type uploadedImage struct {
	URI    string
	CDNURL string
	Name   string
	Format string
}

func doubaoPathURL(acc Account, path string) string {
	return strings.Replace(buildCompletionURL(acc), "/samantha/chat/completion", path, 1)
}

// uploadDoubaoImage 上传图片到豆包并换取可用的附件信息（uri + cdn url）。
func uploadDoubaoImage(ctx context.Context, acc Account, img incomingImage) (*uploadedImage, error) {
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	h := textproto.MIMEHeader{}
	h.Set("Content-Disposition", fmt.Sprintf(`form-data; name="data"; filename="%s"`, img.Name))
	h.Set("Content-Type", img.Mime)
	part, err := mw.CreatePart(h)
	if err != nil {
		return nil, err
	}
	if _, err := part.Write(img.Data); err != nil {
		return nil, err
	}
	if err := mw.WriteField("file_type", img.Format); err != nil {
		return nil, err
	}
	if err := mw.Close(); err != nil {
		return nil, err
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, doubaoPathURL(acc, "/samantha/pages/upload_image"), &buf)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", defaultBrowserUA)
	req.Header.Set("Content-Type", mw.FormDataContentType())
	req.Header.Set("Origin", "https://www.doubao.com")
	req.Header.Set("Referer", "https://www.doubao.com/chat")
	if acc.PassportCSRFToken != "" {
		req.Header.Set("x-tt-passport-csrf-token", acc.PassportCSRFToken)
	}
	if ck := cookieHeader(acc); ck != "" {
		req.Header.Set("Cookie", ck)
	}
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("上传图片失败: %w", err)
	}
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	_ = resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("上传图片失败 HTTP %d: %s", resp.StatusCode, truncate(string(body), 200))
	}
	var up struct {
		Code int    `json:"code"`
		Msg  string `json:"msg"`
		Data struct {
			URI string `json:"uri"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &up); err != nil {
		return nil, fmt.Errorf("上传图片响应解析失败: %s", truncate(string(body), 200))
	}
	if up.Code != 0 {
		return nil, fmt.Errorf("上传图片失败 code=%d: %s", up.Code, up.Msg)
	}
	if up.Data.URI == "" {
		return nil, fmt.Errorf("上传图片未返回 uri")
	}

	payload, _ := json.Marshal(map[string]any{
		"uris":          []string{up.Data.URI},
		"type":          "image",
		"format":        img.Format,
		"expire_second": 3600,
	})
	req2, err := http.NewRequestWithContext(ctx, http.MethodPost, doubaoPathURL(acc, "/alice/message/get_file_url"), bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req2.Header.Set("User-Agent", defaultBrowserUA)
	req2.Header.Set("Content-Type", "application/json")
	req2.Header.Set("Origin", "https://www.doubao.com")
	req2.Header.Set("Referer", "https://www.doubao.com/chat")
	if acc.PassportCSRFToken != "" {
		req2.Header.Set("x-tt-passport-csrf-token", acc.PassportCSRFToken)
	}
	if ck := cookieHeader(acc); ck != "" {
		req2.Header.Set("Cookie", ck)
	}
	resp2, err := upstreamClient.Do(req2)
	if err != nil {
		return nil, fmt.Errorf("获取图片地址失败: %w", err)
	}
	body2, _ := io.ReadAll(io.LimitReader(resp2.Body, 1<<20))
	_ = resp2.Body.Close()
	if resp2.StatusCode != 200 {
		return nil, fmt.Errorf("获取图片地址失败 HTTP %d: %s", resp2.StatusCode, truncate(string(body2), 200))
	}
	var fu struct {
		Code int    `json:"code"`
		Msg  string `json:"msg"`
		Data struct {
			FileURLs []struct {
				URI     string `json:"uri"`
				MainURL string `json:"main_url"`
			} `json:"file_urls"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body2, &fu); err != nil {
		return nil, fmt.Errorf("获取图片地址响应解析失败")
	}
	if fu.Code != 0 {
		return nil, fmt.Errorf("获取图片地址失败 code=%d: %s", fu.Code, fu.Msg)
	}
	if len(fu.Data.FileURLs) == 0 {
		return nil, fmt.Errorf("获取图片地址未返回结果")
	}
	uri := fu.Data.FileURLs[0].URI
	if uri == "" {
		uri = up.Data.URI
	}
	return &uploadedImage{
		URI:    uri,
		CDNURL: fu.Data.FileURLs[0].MainURL,
		Name:   img.Name,
		Format: img.Format,
	}, nil
}

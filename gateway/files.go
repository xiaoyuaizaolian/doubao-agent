package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"hash/crc32"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"time"
)

type incomingFile struct {
	Name string
	Ext  string
	Mime string
	Data []byte
}

type uploadedFile struct {
	URI  string
	Name string
	Size int
	Ext  string
}

func sha256Hex(b []byte) string {
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}

func hmacSHA256(key []byte, data string) []byte {
	m := hmac.New(sha256.New, key)
	_, _ = m.Write([]byte(data))
	return m.Sum(nil)
}

func awsQuoteRFC3986(s string) string {
	const hexDigits = "0123456789ABCDEF"
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		c := s[i]
		if (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
			c == '-' || c == '_' || c == '.' || c == '~' {
			b.WriteByte(c)
		} else {
			b.WriteByte('%')
			b.WriteByte(hexDigits[c>>4])
			b.WriteByte(hexDigits[c&0xf])
		}
	}
	return b.String()
}

// awsSignV4 生成字节 ImageX 代理需要的 AWS Signature V4 头。
func awsSignV4(method, rawurl string, body []byte, accessKey, secretKey, sessionToken string) map[string]string {
	u, err := url.Parse(rawurl)
	if err != nil {
		return nil
	}
	host := u.Hostname()
	path := u.EscapedPath()
	if path == "" {
		path = "/"
	}
	vals := u.Query()
	type kv struct{ k, v string }
	first := make([]kv, 0, len(vals))
	for k, vv := range vals {
		if len(vv) > 0 {
			first = append(first, kv{k, vv[0]})
		} else {
			first = append(first, kv{k, ""})
		}
	}
	sort.Slice(first, func(i, j int) bool { return first[i].k < first[j].k })
	qparts := make([]string, 0, len(first))
	for _, p := range first {
		qparts = append(qparts, awsQuoteRFC3986(p.k)+"="+awsQuoteRFC3986(p.v))
	}
	canonicalQuery := strings.Join(qparts, "&")

	now := time.Now().UTC()
	amzDate := now.Format("20060102T150405Z")
	dateStamp := now.Format("20060102")

	headers := map[string]string{"host": host, "x-amz-date": amzDate}
	if sessionToken != "" {
		headers["x-amz-security-token"] = sessionToken
	}
	keys := make([]string, 0, len(headers))
	for k := range headers {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	signedHeaders := strings.Join(keys, ";")
	var canonHeaders strings.Builder
	for _, k := range keys {
		canonHeaders.WriteString(k + ":" + headers[k] + "\n")
	}
	payloadHash := sha256Hex(body)
	canonicalRequest := method + "\n" + path + "\n" + canonicalQuery + "\n" +
		canonHeaders.String() + "\n" + signedHeaders + "\n" + payloadHash
	credentialScope := dateStamp + "/cn-north-1/imagex/aws4_request"
	stringToSign := "AWS4-HMAC-SHA256\n" + amzDate + "\n" + credentialScope + "\n" + sha256Hex([]byte(canonicalRequest))
	kDate := hmacSHA256([]byte("AWS4"+secretKey), dateStamp)
	kRegion := hmacSHA256(kDate, "cn-north-1")
	kService := hmacSHA256(kRegion, "imagex")
	kSigning := hmacSHA256(kService, "aws4_request")
	signature := hex.EncodeToString(hmacSHA256(kSigning, stringToSign))
	auth := fmt.Sprintf("AWS4-HMAC-SHA256 Credential=%s/%s, SignedHeaders=%s, Signature=%s",
		accessKey, credentialScope, signedHeaders, signature)
	out := map[string]string{
		"Authorization":        auth,
		"x-amz-date":           amzDate,
		"x-amz-content-sha256": payloadHash,
	}
	if sessionToken != "" {
		out["x-amz-security-token"] = sessionToken
	}
	return out
}

func doubaoJSONHeaders(req *http.Request, acc Account) {
	req.Header.Set("User-Agent", defaultBrowserUA)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "https://www.doubao.com")
	req.Header.Set("Referer", "https://www.doubao.com/chat")
	if acc.PassportCSRFToken != "" {
		req.Header.Set("x-tt-passport-csrf-token", acc.PassportCSRFToken)
	}
	if ck := cookieHeader(acc); ck != "" {
		req.Header.Set("Cookie", ck)
	}
}

// uploadDoubaoFile 走 TOS/ImageX 四步流程上传文件，返回 store_uri。
func uploadDoubaoFile(ctx context.Context, acc Account, f incomingFile) (*uploadedFile, error) {
	// 1. prepare_upload
	prepareURL := doubaoPathURL(acc, "/alice/resource/prepare_upload")
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, prepareURL,
		bytes.NewReader([]byte(`{"tenant_id":"5","scene_id":"5","resource_type":1}`)))
	if err != nil {
		return nil, err
	}
	doubaoJSONHeaders(req, acc)
	resp, err := upstreamClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("准备上传失败: %w", err)
	}
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	_ = resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("准备上传失败 HTTP %d: %s", resp.StatusCode, truncate(string(body), 200))
	}
	var prep struct {
		Code int    `json:"code"`
		Msg  string `json:"msg"`
		Data struct {
			ServiceID       string `json:"service_id"`
			UploadAuthToken struct {
				AccessKey    string `json:"access_key"`
				SecretKey    string `json:"secret_key"`
				SessionToken string `json:"session_token"`
			} `json:"upload_auth_token"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &prep); err != nil {
		return nil, fmt.Errorf("准备上传响应解析失败")
	}
	if prep.Code != 0 {
		return nil, fmt.Errorf("准备上传失败 code=%d: %s", prep.Code, prep.Msg)
	}
	ak := prep.Data.UploadAuthToken.AccessKey
	sk := prep.Data.UploadAuthToken.SecretKey
	st := prep.Data.UploadAuthToken.SessionToken
	serviceID := prep.Data.ServiceID

	// 2. ApplyImageUpload
	extDot := ""
	if f.Ext != "" {
		extDot = "." + f.Ext
	}
	applyURL := fmt.Sprintf("https://www.doubao.com/top/v1?Action=ApplyImageUpload&Version=2018-08-01&ServiceId=%s&NeedFallback=true&FileSize=%d&FileExtension=%s&s=jdnfglwfkl",
		url.QueryEscape(serviceID), len(f.Data), url.QueryEscape(extDot))
	req2, err := http.NewRequestWithContext(ctx, http.MethodGet, applyURL, nil)
	if err != nil {
		return nil, err
	}
	for k, v := range awsSignV4("GET", applyURL, nil, ak, sk, st) {
		req2.Header.Set(k, v)
	}
	resp2, err := upstreamClient.Do(req2)
	if err != nil {
		return nil, fmt.Errorf("申请上传地址失败: %w", err)
	}
	body2, _ := io.ReadAll(io.LimitReader(resp2.Body, 1<<20))
	_ = resp2.Body.Close()
	if resp2.StatusCode != 200 {
		return nil, fmt.Errorf("申请上传地址失败 HTTP %d: %s", resp2.StatusCode, truncate(string(body2), 200))
	}
	var apply struct {
		Result struct {
			UploadAddress struct {
				StoreInfos []struct {
					StoreURI string `json:"StoreUri"`
					Auth     string `json:"Auth"`
				} `json:"StoreInfos"`
				SessionKey  string   `json:"SessionKey"`
				UploadHosts []string `json:"UploadHosts"`
			} `json:"UploadAddress"`
		} `json:"Result"`
		ResponseMetadata struct {
			Error struct {
				Code    string `json:"Code"`
				Message string `json:"Message"`
			} `json:"Error"`
		} `json:"ResponseMetadata"`
	}
	if err := json.Unmarshal(body2, &apply); err != nil {
		return nil, fmt.Errorf("申请上传地址响应解析失败")
	}
	if len(apply.Result.UploadAddress.StoreInfos) == 0 {
		e := apply.ResponseMetadata.Error
		return nil, fmt.Errorf("申请上传地址失败: %s %s", e.Code, truncate(e.Message, 200))
	}
	storeInfo := apply.Result.UploadAddress.StoreInfos[0]
	sessionKey := apply.Result.UploadAddress.SessionKey
	tosHost := "tos-mya2lf.vodupload.com"
	if len(apply.Result.UploadAddress.UploadHosts) > 0 && apply.Result.UploadAddress.UploadHosts[0] != "" {
		tosHost = apply.Result.UploadAddress.UploadHosts[0]
	}

	// 3. 上传二进制到 TOS
	uploadURL := "https://" + tosHost + "/upload/v1/" + storeInfo.StoreURI
	req3, err := http.NewRequestWithContext(ctx, http.MethodPost, uploadURL, bytes.NewReader(f.Data))
	if err != nil {
		return nil, err
	}
	req3.Header.Set("Authorization", storeInfo.Auth)
	req3.Header.Set("Content-CRC32", fmt.Sprintf("%08x", crc32.ChecksumIEEE(f.Data)))
	req3.Header.Set("Content-Type", "application/octet-stream")
	resp3, err := upstreamClient.Do(req3)
	if err != nil {
		return nil, fmt.Errorf("上传文件失败: %w", err)
	}
	body3, _ := io.ReadAll(io.LimitReader(resp3.Body, 1<<20))
	_ = resp3.Body.Close()
	var tosResp struct {
		Code    int    `json:"code"`
		Message string `json:"message"`
	}
	_ = json.Unmarshal(body3, &tosResp)
	if tosResp.Code != 2000 {
		return nil, fmt.Errorf("上传文件失败 code=%d: %s", tosResp.Code, truncate(tosResp.Message, 200))
	}

	// 4. CommitImageUpload
	commitURL := fmt.Sprintf("https://www.doubao.com/top/v1?Action=CommitImageUpload&Version=2018-08-01&ServiceId=%s", url.QueryEscape(serviceID))
	commitBody := []byte(fmt.Sprintf(`{"SessionKey":%q}`, sessionKey))
	req4, err := http.NewRequestWithContext(ctx, http.MethodPost, commitURL, bytes.NewReader(commitBody))
	if err != nil {
		return nil, err
	}
	for k, v := range awsSignV4("POST", commitURL, commitBody, ak, sk, st) {
		req4.Header.Set(k, v)
	}
	req4.Header.Set("Content-Type", "application/json")
	resp4, err := upstreamClient.Do(req4)
	if err != nil {
		return nil, fmt.Errorf("确认上传失败: %w", err)
	}
	body4, _ := io.ReadAll(io.LimitReader(resp4.Body, 1<<20))
	_ = resp4.Body.Close()
	var commit struct {
		Result struct {
			Results []struct {
				UriStatus int    `json:"UriStatus"`
				URI       string `json:"Uri"`
			} `json:"Results"`
		} `json:"Result"`
	}
	if err := json.Unmarshal(body4, &commit); err != nil {
		return nil, fmt.Errorf("确认上传响应解析失败")
	}
	if len(commit.Result.Results) == 0 || commit.Result.Results[0].UriStatus != 2000 {
		return nil, fmt.Errorf("确认上传失败: %s", truncate(string(body4), 200))
	}
	return &uploadedFile{URI: storeInfo.StoreURI, Name: f.Name, Size: len(f.Data), Ext: f.Ext}, nil
}

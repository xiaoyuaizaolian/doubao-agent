package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"time"
)

// probeAccount 用一个极小的请求确认账号 Cookie 仍然有效。
func probeAccount(ctx context.Context, acc Account) error {
	st, err := openUpstreamWithAccount(ctx, acc, "ping", false)
	if err != nil {
		return err
	}
	defer st.Close()
	for {
		d, e := st.Next()
		if e == io.EOF {
			return nil
		}
		if e != nil {
			return e
		}
		if d.Content != "" || d.Reasoning != "" {
			return nil
		}
	}
}

type accountCheckResult struct {
	ID    string `json:"id"`
	OK    bool   `json:"ok"`
	Error string `json:"error,omitempty"`
}

func handleAccountsCheck(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 POST", "invalid_request_error")
		return
	}
	accs := accountSnapshot()
	results := make([]accountCheckResult, 0, len(accs))
	for _, a := range accs {
		ctx, cancel := context.WithTimeout(r.Context(), 40*time.Second)
		err := probeAccount(ctx, a)
		cancel()
		if err != nil {
			markAccountFailure(a.ID, err)
			results = append(results, accountCheckResult{ID: a.ID, OK: false, Error: err.Error()})
		} else {
			markAccountOK(a.ID)
			results = append(results, accountCheckResult{ID: a.ID, OK: true})
		}
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"results":  results,
		"accounts": accountStatusList(),
	})
}

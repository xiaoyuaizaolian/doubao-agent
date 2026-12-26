package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

type usageEntry struct {
	TS    int64  `json:"ts"`
	Model string `json:"model"`
	In    int    `json:"in"`
	Out   int    `json:"out"`
	MS    int64  `json:"ms"`
}

var usageMu sync.Mutex

func usagePath() string {
	return filepath.Join(filepath.Dir(cfgPath), "usage.jsonl")
}

func recordUsage(model string, in, out int, ms int64) {
	usageMu.Lock()
	defer usageMu.Unlock()
	p := usagePath()
	if st, err := os.Stat(p); err == nil && st.Size() > 2<<20 {
		if data, err := os.ReadFile(p); err == nil {
			lines := bytes.Split(data, []byte("\n"))
			if len(lines) > 1500 {
				lines = lines[len(lines)-1500:]
			}
			_ = os.WriteFile(p, bytes.Join(lines, []byte("\n")), 0600)
		}
	}
	e := usageEntry{TS: time.Now().Unix(), Model: model, In: in, Out: out, MS: ms}
	b, _ := json.Marshal(e)
	f, err := os.OpenFile(p, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
	if err != nil {
		return
	}
	_, _ = f.Write(append(b, '\n'))
	_ = f.Close()
}

type usageStat struct {
	Requests int   `json:"requests"`
	In       int   `json:"input_tokens"`
	Out      int   `json:"output_tokens"`
	Total    int   `json:"total_tokens"`
	AvgMS    int64 `json:"avg_ms"`
	sumMS    int64
}

func handleUsage(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeAPIError(w, http.StatusMethodNotAllowed, "只支持 GET", "invalid_request_error")
		return
	}
	now := time.Now()
	y, mo, d := now.Date()
	dayStart := time.Date(y, mo, d, 0, 0, 0, 0, now.Location()).Unix()
	var today usageStat
	byModel := map[string]*usageStat{}
	type dayStat struct {
		Date     string `json:"date"`
		Requests int    `json:"requests"`
		Total    int    `json:"total_tokens"`
		AvgMS    int64  `json:"avg_ms"`
	}
	dayStats := make([]dayStat, 7)
	dayIndex := map[string]int{}
	for i := 0; i < 7; i++ {
		t := time.Date(y, mo, d, 0, 0, 0, 0, now.Location()).AddDate(0, 0, i-6)
		key := t.Format("2006-01-02")
		dayStats[i].Date = key
		dayIndex[key] = i
	}
	recent := make([]usageEntry, 0, 60)
	if f, err := os.Open(usagePath()); err == nil {
		sc := bufio.NewScanner(f)
		sc.Buffer(make([]byte, 64*1024), 1<<20)
		for sc.Scan() {
			var e usageEntry
			if json.Unmarshal(sc.Bytes(), &e) != nil {
				continue
			}
			recent = append(recent, e)
			if len(recent) > 60 {
				recent = recent[len(recent)-60:]
			}
			if e.TS >= dayStart {
				today.Requests++
				today.In += e.In
				today.Out += e.Out
				today.sumMS += e.MS
				s := byModel[e.Model]
				if s == nil {
					s = &usageStat{}
					byModel[e.Model] = s
				}
				s.Requests++
				s.In += e.In
				s.Out += e.Out
				s.sumMS += e.MS
			}
			if idx, ok := dayIndex[time.Unix(e.TS, 0).In(now.Location()).Format("2006-01-02")]; ok {
				dayStats[idx].Requests++
				dayStats[idx].Total += e.In + e.Out
				dayStats[idx].AvgMS += e.MS
			}
		}
		_ = f.Close()
	}
	today.Total = today.In + today.Out
	if today.Requests > 0 {
		today.AvgMS = today.sumMS / int64(today.Requests)
	}
	for i := range dayStats {
		if dayStats[i].Requests > 0 {
			dayStats[i].AvgMS = dayStats[i].AvgMS / int64(dayStats[i].Requests)
		}
	}
	models := make([]map[string]any, 0, len(byModel))
	for m, s := range byModel {
		models = append(models, map[string]any{
			"model": m, "requests": s.Requests, "input_tokens": s.In,
			"output_tokens": s.Out, "total_tokens": s.In + s.Out,
		})
	}
	sort.Slice(models, func(i, j int) bool {
		return models[i]["requests"].(int) > models[j]["requests"].(int)
	})
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"today":    today,
		"days":     dayStats,
		"by_model": models,
		"recent":   recent,
	})
}

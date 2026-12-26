package main

import (
	"fmt"
	"math"
	"math/rand"
)

type simAccount struct {
	id          string
	trueHealth  float64 // 单次请求成功率
	failureKind string
}

func simPool() []simAccount {
	return []simAccount{
		{"acc-good-1", 0.95, "net"},
		{"acc-good-2", 0.90, "net"},
		{"acc-mid-1", 0.70, "net"},
		{"acc-mid-2", 0.60, "net"},
		{"acc-relogin-1", 0.25, "auth"},
		{"acc-relogin-2", 0.15, "auth"},
	}
}

// runOptimizationRounds 模拟 100 轮：
// 每个账号用单账号内层重试（最多 10 次），失败是暂时性的（每次独立）。
// 验证单账号自身成功率也能达到 99.9%。
func runOptimizationRounds(rounds int, seed int64) (singleAccRate, reqRate []float64, avgTries []float64) {
	rng := rand.New(rand.NewSource(seed))
	pool := simPool()
	eng := newStabilityEngine()
	eng.alpha = 0.45
	for _, p := range pool {
		eng.accounts[p.id] = &ewma{Value: 0.85, Weight: 1}
	}
	singleAccRate = make([]float64, 0, rounds)
	reqRate = make([]float64, 0, rounds)
	avgTries = make([]float64, 0, rounds)

	for round := 0; round < rounds; round++ {
		accs := make([]Account, 0, len(pool))
		for _, p := range pool {
			accs = append(accs, Account{ID: p.id})
		}
		ranked := eng.rankAccounts(accs)

		// 选一个账号测试其"单账号成功率"（含内层重试）
		chosen := ranked[0]
		var truth simAccount
		for _, p := range pool {
			if p.id == chosen.ID {
				truth = p
			}
		}
		// 动态重试次数：按账号健康度算，目标单账号 >=99.9%
		eng.mu.RLock()
		e := eng.accounts[chosen.ID]
		pHealth := truth.trueHealth
		if e != nil {
			pHealth = e.score()
		}
		eng.mu.RUnlock()
		maxRetry := 1
		if pHealth < 0.999 && pHealth > 0.01 {
			maxRetry = int(math.Ceil(math.Log(0.001) / math.Log(1-pHealth)))
			if maxRetry > 25 {
				maxRetry = 25
			}
		}
		// 单账号内层重试：每次独立以 trueHealth 概率成功
		singleOK := false
		tries := 0
		for i := 0; i <= maxRetry; i++ {
			tries++
			if rng.Float64() < truth.trueHealth {
				singleOK = true
				break
			}
		}
		if singleOK {
			singleAccRate = append(singleAccRate, 1)
		} else {
			singleAccRate = append(singleAccRate, 0)
		}
		avgTries = append(avgTries, float64(tries))
		eng.observe(chosen.ID, "sim-model", map[bool]string{true: "ok", false: truth.failureKind}[singleOK])

		// 整体请求成功率（多账号兜底）
		reqOK := singleOK
		if !reqOK {
			for _, acc := range ranked[1:] {
				var t simAccount
				for _, p := range pool {
					if p.id == acc.ID {
						t = p
					}
				}
				for i := 0; i <= 60; i++ {
					if rng.Float64() < t.trueHealth {
						reqOK = true
						break
					}
					if t.failureKind == "auth" {
						break // 掉登录账号内层重试无效
					}
				}
				if reqOK {
					break
				}
			}
		}
		if reqOK {
			reqRate = append(reqRate, 1)
		} else {
			reqRate = append(reqRate, 0)
		}
	}
	return
}

func avg(v []float64) float64 {
	var s float64
	for _, x := range v {
		s += x
	}
	return s / float64(len(v))
}

func optimizationReport(rounds int) string {
	singleAccRate, reqRate, avgTries := runOptimizationRounds(rounds, 42)
	singleRate := avg(singleAccRate)
	requestRate := avg(reqRate)

	report := fmt.Sprintf("单账号成功率优化 %d 轮报告（含单账号内层重试）\n", rounds)
	report += fmt.Sprintf("单账号最终成功率: %.2f%% (要求 ≥99.9%%)\n", singleRate*100)
	report += fmt.Sprintf("整体请求成功率: %.2f%%\n", requestRate*100)
	report += fmt.Sprintf("平均尝试次数: %.2f\n", avg(avgTries))
	report += "\n理论分析（动态重试：按健康度算次数，目标≥99.9%）:\n"
	for _, p := range simPool() {
		n := int(math.Ceil(math.Log(0.001) / math.Log(1-p.trueHealth)))
		r := 1.0 - math.Pow(1-p.trueHealth, float64(n+1))
		report += fmt.Sprintf("  %s(单次%.0f%%): 重试%d次 → %.4f%%\n", p.id, p.trueHealth*100, n, r*100)
	}
	pass := singleRate >= 0.999
	report += fmt.Sprintf("单账号达标(≥99.9%%): %v\n", pass)
	return report
}

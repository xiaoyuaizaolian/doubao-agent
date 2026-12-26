package main

// ModelSpec 描述一个对外暴露的模型。
// Legacy=true 时走旧的 /samantha/chat/completion + use_deep_think；
// 否则走 /chat/completion，并在 model_config / aggregate_params 里带 model_item_key。
type EffortOption struct {
	Level int    `json:"level"`
	Name  string `json:"name"`
}

type ModelSpec struct {
	ID            string
	Name          string
	Provider      string
	Key           string
	Mode          int // conversation_mode: 1=chat 2=office
	AgentMode     int
	Legacy        bool
	DeepThink     bool
	Extra         map[string]any
	EffortDefault int            `json:"effort_default,omitempty"`
	EffortOptions []EffortOption `json:"effort_options,omitempty"`
}

var modelCatalog = []ModelSpec{
	// 保留的兼容三模型
	{ID: "doubao-pro", Name: "豆包 Pro（快速）", Provider: "doubao", Legacy: true, DeepThink: false},
	{ID: "doubao-think", Name: "豆包 思考", Provider: "doubao", Legacy: true, DeepThink: true},
	{ID: "doubao-expert", Name: "豆包 专家", Provider: "doubao", Legacy: true, DeepThink: true},

	// 豆包（工作模式）
	{ID: "doubao-2.1-auto", Name: "豆包 2.1 Auto", Provider: "doubao", Key: "9", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"total_window_size": "256000"}},
	{ID: "doubao-2.2-turbo", Name: "豆包 2.2 Turbo", Provider: "doubao", Key: "seed-2-2-preview", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "256k", "total_window_size": "256000"}},
	{ID: "doubao-2.1-lite", Name: "豆包 2.1 Lite", Provider: "doubao", Key: "seed-lite-7b", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "256k", "total_window_size": "256000"}},
	{ID: "doubao-2.1-pro", Name: "豆包 2.1 Pro", Provider: "doubao", Key: "5", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"total_window_size": "256000"}},

	// DeepSeek
	{ID: "deepseek-v4.1-flash", Name: "DeepSeek V4.1 Flash", Provider: "deepseek", Key: "person-deepseek-v4-1-flash-261017", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "deepseek-v4-pro", Name: "DeepSeek V4 Pro", Provider: "deepseek", Key: "person-deepseek-v4-pro-ga-260813", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// Kimi
	{ID: "kimi-k3.1-pro-highspeed", Name: "Kimi K3.1 Pro 高速", Provider: "moonshot", Key: "person-kimi-k3-1-pro-highspeed-261111", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "kimi-k3.1-pro", Name: "Kimi K3.1 Pro", Provider: "moonshot", Key: "person-kimi-k3-1-pro-261111", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "kimi-k3", Name: "Kimi K3", Provider: "moonshot", Key: "person-kimi-k3-261111", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// Qwen
	{ID: "qwen4-max", Name: "Qwen 4 Max", Provider: "qwen", Key: "person-qwen4-max", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "qwen3.8-max", Name: "Qwen 3.8 Max", Provider: "qwen", Key: "person-qwen3-8-max", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "qwen3.8-flash", Name: "Qwen 3.8 Flash", Provider: "qwen", Key: "person-qwen3-8-flash", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// GLM
	{ID: "glm-5.4", Name: "GLM 5.4", Provider: "zhipu", Key: "person-glm-5-4", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "glm-5.3", Name: "GLM 5.3", Provider: "zhipu", Key: "person-glm-5-3-261111", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "glm-5.3-flash", Name: "GLM 5.3 Flash", Provider: "zhipu", Key: "person-glm-5-3-flash-261111", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// MiniMax
	{ID: "minimax-m4", Name: "MiniMax M4", Provider: "minimax", Key: "person-minimax-m4", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "minimax-m4-highspeed", Name: "MiniMax M4 高速", Provider: "minimax", Key: "person-minimax-m4-highspeed", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// MiMo
	{ID: "mimo-v2.6-pro", Name: "MiMo V2.6 Pro", Provider: "xiaomi", Key: "person-mimo-v2-6-pro", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
	{ID: "mimo-v2.6-flash", Name: "MiMo V2.6 Flash", Provider: "xiaomi", Key: "person-mimo-v2-6-flash", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},

	// Step
	{ID: "step-5", Name: "Step 5", Provider: "stepfun", Key: "person-step-5", Mode: 2, AgentMode: 1,
		Extra: map[string]any{"memory_profile": "300k_230", "total_window_size": "300000"}},
}

var modelByID = map[string]*ModelSpec{}

func init() {
	for i := range modelCatalog {
		modelByID[modelCatalog[i].ID] = &modelCatalog[i]
	}
}

func findModel(id string) *ModelSpec {
	liveModelsMu.RLock()
	for i := range liveModels {
		if liveModels[i].ID == id {
			m := liveModels[i]
			liveModelsMu.RUnlock()
			return &m
		}
	}
	liveModelsMu.RUnlock()
	if m, ok := modelByID[id]; ok {
		return m
	}
	// 兼容别名：旧版友好 id 不在实时列表时，按内置清单的 key 再找一次
	for i := range modelCatalog {
		if modelCatalog[i].Key == id {
			m := modelCatalog[i]
			return &m
		}
	}
	return nil
}

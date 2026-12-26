package com.doubao2api.agent;

/** 与网关 models.go 一致的模型清单。 */
public final class Models {
    private Models() {}

    public static final String[] IDS = {
            "doubao-pro",
            "doubao-think",
            "doubao-expert",
            "doubao-2.1-auto",
            "doubao-2.2-turbo",
            "doubao-2.1-lite",
            "doubao-2.1-pro",
            "deepseek-v4.1-flash",
            "deepseek-v4-pro",
            "kimi-k3.1-pro-highspeed",
            "kimi-k3.1-pro",
            "kimi-k3",
            "qwen4-max",
            "qwen3.8-max",
            "qwen3.8-flash",
            "glm-5.4",
            "glm-5.3",
            "glm-5.3-flash",
            "minimax-m4",
            "minimax-m4-highspeed",
            "mimo-v2.6-pro",
            "mimo-v2.6-flash",
            "step-5",
    };

    public static final String[] NAMES = {
            "豆包 Pro（快速）",
            "豆包 思考",
            "豆包 专家",
            "豆包 2.1 Auto",
            "豆包 2.2 Turbo",
            "豆包 2.1 Lite",
            "豆包 2.1 Pro",
            "DeepSeek V4.1 Flash",
            "DeepSeek V4 Pro",
            "Kimi K3.1 Pro 高速",
            "Kimi K3.1 Pro",
            "Kimi K3",
            "Qwen 4 Max",
            "Qwen 3.8 Max",
            "Qwen 3.8 Flash",
            "GLM 5.4",
            "GLM 5.3",
            "GLM 5.3 Flash",
            "MiniMax M4",
            "MiniMax M4 高速",
            "MiMo V2.6 Pro",
            "MiMo V2.6 Flash",
            "Step 5",
    };

    public static String nameOf(String id) {
        for (int i = 0; i < IDS.length; i++) {
            if (IDS[i].equals(id)) return NAMES[i];
        }
        return id;
    }
}

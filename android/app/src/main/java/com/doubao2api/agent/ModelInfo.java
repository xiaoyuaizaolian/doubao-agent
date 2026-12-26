package com.doubao2api.agent;

import org.json.JSONArray;
import org.json.JSONObject;

/** /v1/models 返回的模型信息（含推理强度档位）。 */
public final class ModelInfo {
    public String id = "";
    public String name = "";
    public String provider = "";
    public String contextWindow = "";
    public int effortDefault = 0;
    public int[] effortLevels = new int[0];
    public String[] effortNames = new String[0];

    public static ModelInfo fromJson(JSONObject o) {
        ModelInfo m = new ModelInfo();
        m.id = o.optString("id", "");
        m.name = o.optString("name", m.id);
        m.provider = o.optString("owned_by", "");
        m.contextWindow = o.optString("context_window", "");
        JSONObject eff = o.optJSONObject("reasoning_effort");
        if (eff != null) {
            m.effortDefault = eff.optInt("default", 0);
            JSONArray arr = eff.optJSONArray("options");
            if (arr != null && arr.length() > 0) {
                int n = arr.length();
                m.effortLevels = new int[n];
                m.effortNames = new String[n];
                for (int i = 0; i < n; i++) {
                    JSONObject op = arr.optJSONObject(i);
                    m.effortLevels[i] = op == null ? 0 : op.optInt("level", 0);
                    m.effortNames[i] = op == null ? String.valueOf(m.effortLevels[i]) : op.optString("name", "");
                }
            }
        }
        return m;
    }

    public boolean hasEffort() {
        return effortLevels != null && effortLevels.length > 0;
    }

    public String effortName(int level) {
        for (int i = 0; i < effortLevels.length; i++) {
            if (effortLevels[i] == level) return effortNames[i];
        }
        return level > 0 ? String.valueOf(level) : "默认";
    }
}

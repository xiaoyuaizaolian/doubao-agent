package com.doubao2api.agent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 本地多会话存储：chats.json */
public final class ChatStore {
    public static final class Img {
        public String name = "image";
        public String mime = "image/jpeg";
        public String b64 = "";
    }

    public static final class FileAtt {
        public String name = "file";
        public String mime = "application/octet-stream";
        public String b64 = "";
    }

    public static final class Msg {
        public String role = "user";
        public String content = "";
        public String model = "";
        public List<Img> images = new ArrayList<>();
        public List<FileAtt> files = new ArrayList<>();
    }

    public static final class Session {
        public String id = "";
        public String title = "新会话";
        public long updated = 0;
        public boolean starred = false;
        public List<Msg> msgs = new ArrayList<>();
    }

    private final File file;
    private final List<Session> sessions = new ArrayList<>();
    private String currentId = "";

    public ChatStore(Context c) {
        file = new File(c.getFilesDir(), "chats.json");
        load();
        if (sessions.isEmpty() || current() == null) {
            newSession();
        }
    }

    private String readFile() {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private void load() {
        try {
            if (!file.exists()) return;
            String text = readFile();
            if (text.trim().isEmpty()) return;
            parse(new JSONObject(text));
        } catch (Exception ignored) {
        }
    }

    private void parse(JSONObject root) {
        try {
            sessions.clear();
            currentId = root.optString("current", "");
            JSONArray arr = root.optJSONArray("sessions");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Session s = new Session();
                s.id = o.optString("id", "");
                s.title = o.optString("title", "新会话");
                s.updated = o.optLong("updated", 0);
                s.starred = o.optBoolean("starred", false);
                JSONArray mj = o.optJSONArray("msgs");
                if (mj != null) {
                    for (int k = 0; k < mj.length(); k++) {
                        JSONObject mo = mj.optJSONObject(k);
                        if (mo == null) continue;
                        Msg m = new Msg();
                        m.role = mo.optString("role", "user");
                        m.content = mo.optString("content", "");
                        m.model = mo.optString("model", "");
                        JSONArray ij = mo.optJSONArray("images");
                        if (ij != null) {
                            for (int x = 0; x < ij.length(); x++) {
                                JSONObject io = ij.optJSONObject(x);
                                if (io == null) continue;
                                Img im = new Img();
                                im.name = io.optString("name", "image");
                                im.mime = io.optString("mime", "image/jpeg");
                                im.b64 = io.optString("b64", "");
                                m.images.add(im);
                            }
                        }
                        JSONArray fj = mo.optJSONArray("files");
                        if (fj != null) {
                            for (int x = 0; x < fj.length(); x++) {
                                JSONObject io = fj.optJSONObject(x);
                                if (io == null) continue;
                                FileAtt fa = new FileAtt();
                                fa.name = io.optString("name", "file");
                                fa.mime = io.optString("mime", "application/octet-stream");
                                fa.b64 = io.optString("b64", "");
                                m.files.add(fa);
                            }
                        }
                        s.msgs.add(m);
                    }
                }
                if (!s.id.isEmpty()) sessions.add(s);
            }
            if (currentId.isEmpty() && !sessions.isEmpty()) {
                currentId = sessions.get(0).id;
            }
        } catch (Exception ignored) {
        }
    }

    public List<Session> all() {
        return sessions;
    }

    public Session current() {
        for (Session s : sessions) {
            if (s.id.equals(currentId)) return s;
        }
        return sessions.isEmpty() ? null : sessions.get(0);
    }

    public Session byId(String id) {
        for (Session s : sessions) {
            if (s.id.equals(id)) return s;
        }
        return null;
    }

    public void setStarred(String id, boolean starred) {
        Session s = byId(id);
        if (s == null) return;
        s.starred = starred;
        save();
    }

    public Session newSession() {
        Session s = new Session();
        s.id = "c" + System.currentTimeMillis();
        s.title = "新会话";
        s.updated = System.currentTimeMillis();
        sessions.add(0, s);
        currentId = s.id;
        save();
        return s;
    }

    public void switchTo(String id) {
        currentId = id;
        save();
    }

    public void rename(String id, String title) {
        for (Session s : sessions) {
            if (s.id.equals(id)) {
                s.title = title == null || title.trim().isEmpty() ? "新会话" : title.trim();
                s.updated = System.currentTimeMillis();
                break;
            }
        }
        save();
    }

    public void delete(String id) {
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id.equals(id)) {
                sessions.remove(i);
                break;
            }
        }
        if (sessions.isEmpty()) {
            newSession();
            return;
        }
        if (id.equals(currentId)) {
            currentId = sessions.get(0).id;
        }
        save();
    }

    public void addMsg(Msg m) {
        Session s = current();
        if (s == null) return;
        addMsgTo(s.id, m);
    }

    public void addMsgTo(String sessionId, Msg m) {
        Session s = byId(sessionId);
        if (s == null) return;
        s.msgs.add(m);
        s.updated = System.currentTimeMillis();
        if ("user".equals(m.role) && (s.title.equals("新会话") || s.title.isEmpty())) {
            String t = m.content == null ? "" : m.content.replace('\n', ' ').trim();
            if (t.isEmpty() && m.images != null && !m.images.isEmpty()) t = "[图片]";
            if (!t.isEmpty()) {
                s.title = t.length() > 18 ? t.substring(0, 18) + "…" : t;
            }
        }
        save();
    }

    public void removeTrailingAssistant() {
        Session s = current();
        if (s != null) removeTrailingAssistant(s.id);
    }

    public void removeTrailingAssistant(String sessionId) {
        Session s = byId(sessionId);
        if (s == null) return;
        while (!s.msgs.isEmpty() && "assistant".equals(s.msgs.get(s.msgs.size() - 1).role)) {
            s.msgs.remove(s.msgs.size() - 1);
        }
        save();
    }

    private JSONObject toJsonObject() {
        JSONObject root = new JSONObject();
        try {
            root.put("current", currentId);
            JSONArray arr = new JSONArray();
            for (Session s : sessions) {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("title", s.title);
                o.put("updated", s.updated);
                o.put("starred", s.starred);
                JSONArray mj = new JSONArray();
                for (Msg m : s.msgs) {
                    JSONObject mo = new JSONObject();
                    mo.put("role", m.role);
                    mo.put("content", m.content);
                    if (m.model != null && !m.model.isEmpty()) mo.put("model", m.model);
                    if (m.images != null && !m.images.isEmpty()) {
                        JSONArray ij = new JSONArray();
                        for (Img im : m.images) {
                            JSONObject io = new JSONObject();
                            io.put("name", im.name);
                            io.put("mime", im.mime);
                            io.put("b64", im.b64);
                            ij.put(io);
                        }
                        mo.put("images", ij);
                    }
                    if (m.files != null && !m.files.isEmpty()) {
                        JSONArray fj = new JSONArray();
                        for (FileAtt fa : m.files) {
                            JSONObject io = new JSONObject();
                            io.put("name", fa.name);
                            io.put("mime", fa.mime);
                            io.put("b64", fa.b64);
                            fj.put(io);
                        }
                        mo.put("files", fj);
                    }
                    mj.put(mo);
                }
                o.put("msgs", mj);
                arr.put(o);
            }
            root.put("sessions", arr);
        } catch (Exception ignored) {
        }
        return root;
    }

    public JSONObject toJson() {
        return toJsonObject();
    }

    public void fromJson(JSONObject root) {
        parse(root);
        if (sessions.isEmpty()) {
            newSession();
            return;
        }
        save();
    }

    public void save() {
        try {
            String text = toJsonObject().toString();
            File tmp = new File(file.getParentFile(), "chats.json.tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream fo = new FileOutputStream(file)) {
                    fo.write(text.getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    public static String exportText(Session s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        b.append(s.title).append('\n');
        b.append("————————————\n");
        for (Msg m : s.msgs) {
            b.append("user".equals(m.role) ? "我：" : "豆包：");
            b.append(m.content == null ? "" : m.content);
            if (m.images != null && !m.images.isEmpty()) {
                b.append(" [图片×").append(m.images.size()).append(']');
            }
            if (m.files != null && !m.files.isEmpty()) {
                b.append(" [文件×").append(m.files.size()).append(']');
            }
            b.append('\n');
        }
        return b.toString();
    }
}

package app.dayline;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Append to the user's existing document. The visible line and its retry marker commit together. */
final class DocsExport {
    static final String SCOPE = "https://www.googleapis.com/auth/documents";
    static AuthorizationRequest authorization() {
        return AuthorizationRequest.builder().setRequestedScopes(Collections.singletonList(new Scope(SCOPE))).build();
    }

    static String documentId(String input) {
        String value = input.trim();
        if (value.matches("[A-Za-z0-9_-]+")) return value;
        Uri uri = Uri.parse(value);
        if (!"https".equals(uri.getScheme()) || !"docs.google.com".equals(uri.getHost())) return null;
        List<String> parts = uri.getPathSegments();
        if (parts.isEmpty() || !parts.get(0).equals("document")) return null;
        int at = parts.indexOf("d");
        if (at < 1 || at + 1 >= parts.size()) return null;
        String id = parts.get(at + 1);
        return id.matches("[A-Za-z0-9_-]+") ? id : null;
    }

    static JSONObject appendRequest(JSONObject doc, String text, String token) throws JSONException {
        String name = "dayline_" + token;
        JSONObject ranges = doc.optJSONObject("namedRanges");
        if (ranges != null && ranges.has(name)) return null;
        JSONArray content = doc.getJSONObject("body").getJSONArray("content");
        JSONObject tail = content.getJSONObject(content.length() - 1);
        int index = tail.getInt("endIndex") - 1;
        String line = (index > tail.optInt("startIndex", 0) ? "\n" : "") + text + "\n";
        JSONObject insert = new JSONObject().put("text", line)
                .put("location", new JSONObject().put("index", index));
        JSONObject marker = new JSONObject().put("name", name)
                .put("range", new JSONObject().put("startIndex", index).put("endIndex", index + line.length()));
        return new JSONObject().put("writeControl", new JSONObject().put("requiredRevisionId", doc.getString("revisionId")))
                .put("requests", new JSONArray().put(new JSONObject().put("insertText", insert))
                        .put(new JSONObject().put("createNamedRange", marker)));
    }

    private static final Object DESTINATION = new Object();

    /** An unacknowledged POST belongs to one document even if Android kills this process. */
    static boolean setDocument(Context c, String id) {
        return setDocument(SyncWork.prefs(c), Journal.get(c).dao(), id);
    }

    static boolean setDocument(SharedPreferences prefs, JournalDao dao, String id) {
        synchronized (DESTINATION) {
            String active = prefs.getString("postingDoc", "");
            if (!active.isEmpty() && !active.equals(id)) {
                String token = prefs.getString("postingTopic", "");
                for (TopicRow row : dao.topics()) if (row.token.equals(token)) return false;
            }
            return prefs.edit().putString("docId", id).remove("status_DOCS").commit();
        }
    }

    static synchronized void drain(Context c) throws Exception {
        JournalDao dao = Journal.get(c).dao();
        List<TopicRow> rows = dao.topics();
        if (rows.isEmpty()) return;
        String id = SyncWork.prefs(c).getString("docId", "");
        if (id.isEmpty()) throw new SyncWork.NeedsSetup("Укажите документ в разделе «Темы для психолога».");
        AuthorizationClient auth = Identity.getAuthorizationClient(c);
        AuthorizationResult grant;
        try {
            grant = Tasks.await(auth.authorize(authorization()), 30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException error) {
            if (error.getCause() instanceof com.google.android.gms.common.api.ApiException api) {
                int code = api.getStatusCode();
                if (code == 4 || code == 10 || code == 17)
                    throw new SyncWork.NeedsSetup("Подключите Google Play services и проверьте доступ OAuth для этой сборки.");
            }
            throw error;
        }
        if (grant.hasResolution() || grant.getAccessToken() == null)
            throw new SyncWork.NeedsSetup("Подключите Google в разделе «Темы для психолога».");
        String token = grant.getAccessToken();
        try {
            deliver(dao, SyncWork.prefs(c), rows, (url, body) -> request(url, token, body));
        } catch (HttpFailure failure) {
            if (failure.code == 401) {
                Tasks.await(auth.clearToken(ClearTokenRequest.builder().setToken(token).build()), 15, TimeUnit.SECONDS);
            }
            if (failure.code == 403 || failure.code == 404) {
                throw new SyncWork.NeedsSetup("Проверьте доступ Google-аккаунта к документу и включение Google Docs API.");
            }
            throw failure;
        }
    }

    static boolean tabContainsMarker(JSONArray tabs, String name) throws JSONException {
        if (tabs == null) return false;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = tabs.getJSONObject(i);
            JSONObject content = tab.optJSONObject("documentTab");
            JSONObject ranges = content == null ? null : content.optJSONObject("namedRanges");
            if (ranges != null && ranges.has(name)) return true;
            if (tabContainsMarker(tab.optJSONArray("childTabs"), name)) return true;
        }
        return false;
    }

    interface Transport {
        JSONObject request(String url, JSONObject body) throws IOException, JSONException;
    }

    static void deliver(JournalDao dao, SharedPreferences prefs, List<TopicRow> rows, Transport transport) throws Exception {
        for (TopicRow row : rows) {
            boolean unresolved = row.token.equals(prefs.getString("postingTopic", ""));
            String id = prefs.getString(unresolved ? "postingDoc" : "docId", "");
            String url = "https://docs.googleapis.com/v1/documents/" + id;
            JSONObject doc = transport.request(url + "?fields=revisionId,namedRanges,body(content(startIndex,endIndex))", null);
            if (!doc.has("revisionId")) throw new SyncWork.NeedsSetup("Для записи тем нужен доступ к документу на редактирование.");
            JSONObject batch = appendRequest(doc, row.text, row.token);
            // An uncertain POST may have landed on a tab which the user subsequently moved.
            if (unresolved && batch != null) {
                JSONObject tabs = transport.request(url + "?includeTabsContent=true&fields=tabs(documentTab(namedRanges),childTabs)", null);
                if (tabContainsMarker(tabs.optJSONArray("tabs"), "dayline_" + row.token)) batch = null;
            }
            if (batch != null) {
                synchronized (DESTINATION) {
                    if (!unresolved && !id.equals(prefs.getString("docId", ""))) throw new IOException("Изменился документ");
                    if (!prefs.edit().putString("postingDoc", id).putString("postingTopic", row.token).commit())
                        throw new IOException("Не удалось сохранить назначение");
                }
                try {
                    transport.request(url + ":batchUpdate", batch);
                } catch (HttpFailure refusal) {
                    if (!unresolved && refusal.code >= 400 && refusal.code < 500 && refusal.code != 408) {
                        synchronized (DESTINATION) {
                            prefs.edit().remove("postingDoc").remove("postingTopic").commit();
                        }
                    }
                    throw refusal;
                }
            }
            synchronized (DESTINATION) {
                dao.removeTopic(row.id);
                prefs.edit().remove("postingDoc").remove("postingTopic").putLong("docsUpdated", System.currentTimeMillis()).commit();
            }
        }
    }

    private static JSONObject request(String url, String token, JSONObject body) throws IOException, JSONException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new HttpFailure(code);
            StringBuilder response = new StringBuilder();
            try (Reader reader = new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)) {
                char[] chunk = new char[4096];
                int read;
                while ((read = reader.read(chunk)) != -1) response.append(chunk, 0, read);
            }
            return new JSONObject(response.toString());
        } finally { conn.disconnect(); }
    }

    static final class HttpFailure extends IOException {
        final int code;
        HttpFailure(int code) { super("Docs HTTP " + code); this.code = code; }
    }
}

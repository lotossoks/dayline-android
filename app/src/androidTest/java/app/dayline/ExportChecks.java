package app.dayline;

import android.content.Intent;
import org.json.JSONArray;
import org.json.JSONObject;

final class ExportChecks {
    static void run(android.content.Context context) throws Exception {
        Intent keep = DayTasksActivity.shareIntent("2026-12-06", "Купить билет\nПозвонить");
        check(Intent.ACTION_SEND.equals(keep.getAction()));
        check("com.google.android.keep".equals(keep.getPackage()) && "text/plain".equals(keep.getType()));
        check(keep.getStringExtra(Intent.EXTRA_TEXT).contains("Купить билет\nПозвонить"));
        String id = "12_abc-345";
        check(id.equals(DocsExport.documentId("https://docs.google.com/document/d/" + id + "/edit")));
        check(DocsExport.documentId("https://example.org/document/d/bad/edit") == null);
        JSONObject doc = new JSONObject("{\"revisionId\":\"rev\",\"body\":{\"content\":[{\"startIndex\":7,\"endIndex\":8}]}}");
        JSONObject batch = DocsExport.appendRequest(doc, "тема 🕐", "unique");
        JSONArray actions = batch.getJSONArray("requests");
        check(actions.getJSONObject(0).getJSONObject("insertText").getJSONObject("location").getInt("index") == 7);
        JSONObject marker = actions.getJSONObject(1).getJSONObject("createNamedRange");
        check(marker.getString("name").equals("dayline_unique"));
        check(marker.getJSONObject("range").getInt("endIndex") - 7 == "тема 🕐\n".length());
        check(batch.getJSONObject("writeControl").getString("requiredRevisionId").equals("rev"));
        doc.put("namedRanges", new JSONObject().put("dayline_unique", new JSONObject()));
        check(DocsExport.appendRequest(doc, "тема 🕐", "unique") == null);
        retryAfterLostResponse(context);
    }
    private static void retryAfterLostResponse(android.content.Context c) throws Exception {
        String dbName = "test-docs-queue.db";
        c.deleteDatabase(dbName);
        Journal journal = Journal.open(c, dbName);
        var prefs = c.getSharedPreferences("test-docs-queue", 0);
        prefs.edit().clear().putString("docId", "original").commit();
        try {
            JournalDao dao = journal.dao();
            TopicRow row = new TopicRow();
            row.text = "Обсудить сон"; row.token = "retry";
            dao.insertTopic(row); dao.insertTopic(row);
            JSONObject remote = new JSONObject("{\"revisionId\":\"1\",\"body\":{\"content\":[{\"startIndex\":1,\"endIndex\":2}]}}");
            int[] writes = {0};
            DocsExport.Transport server = (url, body) -> {
                check(url.contains("/original"));
                if (url.contains("includeTabsContent")) {
                    JSONObject oldTab = new JSONObject().put("documentTab", new JSONObject()
                            .put("namedRanges", new JSONObject().put("dayline_retry", new JSONObject())));
                    return new JSONObject().put("tabs", new JSONArray().put(new JSONObject().put("childTabs", new JSONArray().put(oldTab))));
                }
                if (body == null) return remote;
                writes[0]++;
                // The first tab changed after the network timeout; the original is now nested.
                throw new java.io.IOException("lost acknowledgement");
            };
            try { DocsExport.deliver(dao, prefs, dao.topics(), server); throw new AssertionError("injected disconnect"); }
            catch (java.io.IOException expected) { check(dao.topics().size() == 1); }
            check(!DocsExport.setDocument(prefs, dao, "another"));
            DocsExport.deliver(dao, prefs, dao.topics(), server);
            check(dao.topics().isEmpty() && writes[0] == 1 && DocsExport.setDocument(prefs, dao, "another"));
            row.token = "rejected"; dao.insertTopic(row);
            try {
                DocsExport.deliver(dao, prefs, dao.topics(), (url, body) -> {
                    if (body == null) return remote;
                    throw new DocsExport.HttpFailure(403);
                });
                throw new AssertionError("injected denial");
            } catch (DocsExport.HttpFailure expected) {
                check(dao.topics().size() == 1 && DocsExport.setDocument(prefs, dao, "permitted"));
            }
        } finally {
            journal.close(); c.deleteDatabase(dbName); prefs.edit().clear().commit();
        }
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError("Экспорт заметок"); }
}

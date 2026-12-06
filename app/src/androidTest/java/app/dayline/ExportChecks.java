package app.dayline;

import android.content.Intent;
import org.json.JSONArray;
import org.json.JSONObject;

final class ExportChecks {
    static void run() throws Exception {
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
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError("Экспорт заметок"); }
}

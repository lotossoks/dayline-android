package app.dayline;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class JournalBackup {
    private static final String FORMAT = "dayline";
    private static final int VERSION = 5;
    private static final List<String> ROLES = Arrays.asList(Category.WORK, Category.STUDY, Category.SLEEP,
            Category.BREAK, Category.OTHER);

    private JournalBackup() {}

    public static final class Snapshot {
        private final List<Category> categories;
        private final List<Subcategory> subjects;
        private final int version;
        private final List<Entry> events;
        private final List<JournalMetric> metrics;
        private final List<DayDraft> drafts;

        private Snapshot(int version, List<Category> categories, List<Subcategory> subjects, List<Entry> events, List<JournalMetric> metrics,
                         List<DayDraft> drafts) {
            this.version = version;
            this.categories = categories;
            this.subjects = subjects;
            this.events = events;
            this.metrics = metrics;
            this.drafts = drafts;
        }
    }

    private static Snapshot capture(Journal journal) {
        return journal.runInTransaction(() -> {
            JournalDao dao = journal.dao();
            return new Snapshot(VERSION, dao.allCategories(), dao.allSubcategories(), dao.recent(-1), dao.backupMetrics(), dao.backupDrafts());
        });
    }

    public static void write(Journal journal, OutputStream output, long now) throws IOException {
        Snapshot data = capture(journal);
        JsonWriter json = new JsonWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        json.beginObject();
        json.name("format").value(FORMAT);
        json.name("version").value(VERSION);
        json.name("exportedAt").value(now);
        json.name("categories").beginArray();
        for (Category category : data.categories) {
            json.beginObject()
                    .name("type").value(category.type)
                    .name("name").value(category.name)
                    .name("role").value(category.role)
                    .name("remindBreak").value(category.remindBreak)
                    .name("archived").value(category.archived)
                    .name("background").value(category.background)
                    .name("color").value(category.color)
                    .name("calendarTitle").value(category.calendarTitle)
                    .endObject();
        }
        json.endArray();
        json.name("subcategories").beginArray();
        for (Subcategory item : data.subjects) {
            json.beginObject().name("id").value(item.id).name("type").value(item.type)
                    .name("name").value(item.name).name("archived").value(item.archived).endObject();
        }
        json.endArray();
        json.name("events").beginArray();
        for (Entry event : data.events) {
            long end = event.endTs == null ? Math.max(event.startTs, now) : event.endTs;
            json.beginObject()
                    .name("id").value(event.id)
                    .name("type").value(event.type)
                    .name("startTs").value(event.startTs)
                    .name("endTs").value(end)
                    .name("comment").value(event.comment)
                    .name("subcategoryId").value(event.subcategoryId)
                    .name("subcategoryName").value(event.subcategoryName)
                    .name("phaseOne").value(event.phaseOne)
                    .endObject();
        }
        json.endArray();
        json.name("metrics").beginArray();
        for (JournalMetric metric : data.metrics) {
            json.beginObject()
                    .name("id").value(metric.id)
                    .name("kind").value(metric.kind)
                    .name("ts").value(metric.ts)
                    .name("eventId").value(metric.eventId)
                    .endObject();
        }
        json.endArray();
        json.name("drafts").beginArray();
        for (DayDraft draft : data.drafts) {
            json.beginObject()
                    .name("id").value(draft.id)
                    .name("text").value(draft.text)
                    .name("state").value(draft.state)
                    .name("detachedEnd").value(draft.detachedEnd)
                    .endObject();
        }
        json.endArray();
        json.endObject();
        json.flush();
    }

    /** Read and validate a document before opening the destination transaction. */
    public static Snapshot read(Context context, InputStream input, long now) throws IOException, JSONException {
        JsonReader json = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
        String format = null;
        long version = 0;
        long exportedAt = 0;
        List<JSONObject> categoryRows = null;
        List<Subcategory> subjects = null;
        List<Entry> events = null;
        List<JournalMetric> metrics = null;
        List<DayDraft> drafts = null;
        JSONObject legacyRows = new JSONObject();
        Set<String> fields = new HashSet<>();

        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            require(fields.add(name), "В копии повторяется раздел.");
            switch (name) {
                case "format" -> format = json.nextString();
                case "version" -> version = readInteger(json);
                case "exportedAt" -> exportedAt = readInteger(json);
                case "subcategories" -> subjects = readRows(json, JournalBackup::subject);
                case "categories" -> categoryRows = readRows(json, row -> row);
                case "events" -> events = readRows(json, JournalBackup::event);
                case "metrics" -> metrics = readRows(json, JournalBackup::metric);
                case "drafts" -> drafts = readRows(json, JournalBackup::draft);
                case "groups", "tasks", "sessions" -> legacyRows.put(name,
                        new JSONArray(readRows(json, row -> row)));
                default -> json.skipValue();
            }
        }
        json.endObject();
        require(json.peek() == JsonToken.END_DOCUMENT && FORMAT.equals(format), "Это не копия Dayline.");

        if (version == 1) {
            legacyRows.put("format", format).put("version", version);
            return legacy(context, legacyRows.toString(), Math.max(now, exportedAt));
        }
        require(version >= 2 && version <= VERSION, "Неподдерживаемая версия копии Dayline.");
        require(categoryRows != null && events != null && metrics != null && drafts != null,
                "В копии отсутствует обязательный раздел.");
        require(version == 2 || subjects != null, "В копии отсутствуют подкатегории.");
        List<Category> categories = new ArrayList<>(categoryRows.size());
        for (JSONObject row : categoryRows) categories.add(category(row, version));
        Snapshot snapshot = new Snapshot((int) version, categories, subjects == null ? new ArrayList<>() : subjects, events, metrics, drafts);
        validateReferences(snapshot);
        return snapshot;
    }

    @FunctionalInterface
    private interface ParseRow<T> { T parse(JSONObject row) throws JSONException; }

    private static <T> List<T> readRows(JsonReader json, ParseRow<T> parser) throws IOException, JSONException {
        List<T> result = new ArrayList<>();
        json.beginArray();
        while (json.hasNext()) {
            JSONObject row = new JSONObject();
            json.beginObject();
            while (json.hasNext()) {
                String name = json.nextName();
                require(!row.has(name), "В копии повторяется поле.");
                switch (json.peek()) {
                    case STRING -> row.put(name, json.nextString());
                    case NUMBER -> row.put(name, readInteger(json));
                    case BOOLEAN -> row.put(name, json.nextBoolean());
                    case NULL -> { json.nextNull(); row.put(name, JSONObject.NULL); }
                    default -> throw new JSONException("В копии повреждено поле.");
                }
            }
            json.endObject();
            result.add(parser.parse(row));
        }
        json.endArray();
        return result;
    }

    private static long readInteger(JsonReader json) throws IOException, JSONException {
        require(json.peek() == JsonToken.NUMBER, "В копии ожидается целое число.");
        try {
            return Long.parseLong(json.nextString());
        } catch (NumberFormatException invalid) {
            throw new JSONException("В копии ожидается целое число.");
        }
    }

    private static Snapshot legacy(Context context, String text, long now) throws JSONException {
        String name = "legacy-backup-" + UUID.randomUUID() + ".db";
        try {
            Store old = new Store(context, name);
            try {
                old.restore(text, now);
            } finally {
                old.close();
            }
            Journal migrated = Journal.open(context, name);
            try {
                return capture(migrated);
            } finally {
                migrated.close();
            }
        } finally {
            context.deleteDatabase(name);
        }
    }

    private static Category category(JSONObject row, long version) throws JSONException {
        Category category = new Category();
        category.type = string(row, "type");
        category.name = string(row, "name");
        category.role = string(row, "role");
        category.remindBreak = row.has("remindBreak") ? row.getBoolean("remindBreak")
                : Category.WORK.equals(category.role) || Category.STUDY.equals(category.role);
        if (version >= 4) {
            require(row.opt("archived") instanceof Boolean && row.opt("background") instanceof Boolean,
                    "В копии повреждены параметры категории.");
            category.archived = row.getBoolean("archived");
            category.background = row.getBoolean("background");
        }
        long color = integer(row, "color");
        require(!category.type.trim().isEmpty() && !category.name.trim().isEmpty() && ROLES.contains(category.role)
                && color >= Integer.MIN_VALUE && color <= Integer.MAX_VALUE, "В копии повреждена категория.");
        category.color = (int) color;
        category.calendarTitle = optionalString(row, "calendarTitle");
        return category;
    }

    private static Subcategory subject(JSONObject row) throws JSONException {
        Subcategory item = new Subcategory();
        item.id = integer(row, "id");
        item.name = string(row, "name");
        item.type = string(row, "type");
        item.archived = row.getBoolean("archived");
        require(validId(item.id) && !item.name.trim().isEmpty(), "В копии повреждена подкатегория.");
        return item;
    }

    private static Entry event(JSONObject row) throws JSONException {
        Entry event = new Entry();
        event.id = integer(row, "id");
        event.type = string(row, "type");
        event.startTs = integer(row, "startTs");
        event.endTs = integer(row, "endTs");
        event.subcategoryId = row.isNull("subcategoryId") ? null : integer(row, "subcategoryId");
        event.subcategoryName = optionalString(row, "subcategoryName");
        event.comment = optionalString(row, "comment");
        Object phase = row.get("phaseOne");
        require(validId(event.id) && event.startTs > 0 && event.endTs >= event.startTs && phase instanceof Boolean,
                "В копии повреждена запись истории.");
        event.phaseOne = (Boolean) phase;
        return event;
    }

    private static JournalMetric metric(JSONObject row) throws JSONException {
        JournalMetric metric = new JournalMetric();
        metric.id = integer(row, "id");
        metric.kind = string(row, "kind");
        metric.ts = integer(row, "ts");
        metric.eventId = integer(row, "eventId");
        require(validId(metric.id) && !metric.kind.trim().isEmpty() && metric.ts > 0,
                "В копии повреждена метрика.");
        return metric;
    }

    private static DayDraft draft(JSONObject row) throws JSONException {
        DayDraft draft = new DayDraft();
        draft.id = integer(row, "id");
        draft.detachedEnd = row.isNull("detachedEnd") ? null : integer(row, "detachedEnd");
        draft.text = string(row, "text");
        long state = integer(row, "state");
        require(state == 0 || state == 1, "В копии повреждён черновик.");
        draft.state = (int) state;
        return draft;
    }

    private static void validateReferences(Snapshot snapshot) throws JSONException {
        Map<String, Category> categories = new HashMap<>();
        Map<Long, Entry> events = new HashMap<>();
        Set<Long> metrics = new HashSet<>();
        Set<Long> drafts = new HashSet<>();

        require(!snapshot.categories.isEmpty(), "В копии нет категорий.");
        for (Category category : snapshot.categories) {
            require(categories.put(category.type, category) == null, "В копии повторяется категория.");
        }
        Map<Long,String> subjects = new HashMap<>();
        for (Subcategory item : snapshot.subjects) {
            Category parent = categories.get(item.type);
            require(parent != null && !parent.background && (!parent.archived || item.archived)
                    && subjects.put(item.id, item.type) == null, "В копии повреждена подкатегория.");
        }
        for (Entry event : snapshot.events) {
            require(event.subcategoryId == null ? event.subcategoryName == null : event.type.equals(subjects.get(event.subcategoryId))
                    && event.subcategoryName != null, "В копии повреждена подкатегория записи.");
            require(categories.containsKey(event.type) && events.put(event.id, event) == null,
                    "В копии повреждена запись истории.");
        }
        for (JournalMetric metric : snapshot.metrics) {
            require((metric.eventId == 0 || events.containsKey(metric.eventId)) && metrics.add(metric.id),
                    "В копии повреждена метрика.");
        }
        for (DayDraft draft : snapshot.drafts) {
            Entry event = events.get(draft.id);
            require(validId(draft.id) && drafts.add(draft.id) && (event == null ? draft.detachedEnd != null && draft.detachedEnd > 0 : event.phaseOne), "В копии повреждён черновик.");
        }
    }

    private static long integer(JSONObject row, String name) throws JSONException {
        Object value = row.get(name);
        require(value instanceof Integer || value instanceof Long, "В копии ожидается целое число.");
        return ((Number) value).longValue();
    }

    private static String string(JSONObject row, String name) throws JSONException {
        Object value = row.get(name);
        require(value instanceof String, "В копии ожидается текст.");
        return (String) value;
    }

    private static String optionalString(JSONObject row, String name) throws JSONException {
        return row.isNull(name) ? null : string(row, name);
    }

    private static boolean validId(long id) {
        return id > 0 && id < Long.MAX_VALUE;
    }

    private static void require(boolean valid, String message) throws JSONException {
        if (!valid) throw new JSONException(message);
    }

    public static void restore(Journal journal, Snapshot snapshot) {
        journal.runInTransaction(() -> {
            SupportSQLiteDatabase db = journal.getOpenHelper().getWritableDatabase();
            db.execSQL("DELETE FROM day_draft");
            db.execSQL("DELETE FROM metric");
            db.execSQL("DELETE FROM break_reminder");
            db.execSQL("DELETE FROM event");
            db.execSQL("DELETE FROM calendar_removal");
            db.execSQL("DELETE FROM subcategory");
            db.execSQL("DELETE FROM category");

            JournalDao dao = journal.dao();
            dao.restoreCategories(snapshot.categories);
            dao.restoreSubcategories(snapshot.subjects);
            if (snapshot.version == 2) JournalUpgrade.seedStudy(db);
            if (snapshot.version < 4) JournalUpgradeV4.seedOffice(db);
            if (snapshot.version < 5) JournalUpgradeV5.applyCategoryColors(db);
            dao.restoreEvents(snapshot.events);
            dao.restoreMetrics(snapshot.metrics);
            dao.restoreDrafts(snapshot.drafts);
            dao.advanceForegroundRevision();
            // Orphaned drafts still own their historical IDs, including after restoring to a fresh phone.
            db.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT 'event',0 WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name='event')");
            db.execSQL("UPDATE sqlite_sequence SET seq=MAX(seq,COALESCE((SELECT MAX(id) FROM day_draft),0)) WHERE name='event'");
        });
    }
}

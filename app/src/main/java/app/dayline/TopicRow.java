package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "topic", indices = @Index(value = "token", unique = true))
public final class TopicRow {
    @PrimaryKey(autoGenerate = true) public long id;
    @NonNull public String token = "";
    @NonNull public String text = "";
}

package app.dayline;

import androidx.annotation.NonNull;
import androidx.room.*;

@Entity(tableName = "subcategory", foreignKeys = @ForeignKey(entity = Category.class,
        parentColumns = "type", childColumns = "type"), indices = @Index("type"))
public final class Subcategory {
    @PrimaryKey(autoGenerate = true) public long id;
    @NonNull public String type = "";
    @NonNull public String name = "";
    public boolean archived;
}

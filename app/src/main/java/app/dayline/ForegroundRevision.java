package app.dayline;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

/** Device-local generation of foreground commands, including after a backup restore. */
@Entity(tableName = "foreground_revision")
public final class ForegroundRevision {
    @PrimaryKey public int singleton;
    public long revision;
}

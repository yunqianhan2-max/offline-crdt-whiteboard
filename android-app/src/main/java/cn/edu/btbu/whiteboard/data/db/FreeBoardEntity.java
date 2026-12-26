package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "free_board", indices = @Index({"is_shared", "last_opened_at"}))
public final class FreeBoardEntity {
    @PrimaryKey @NonNull @ColumnInfo(name = "board_id")
    public final String boardId;
    @NonNull public final String title;
    @ColumnInfo(name = "last_opened_at") public final long lastOpenedAt;
    public final boolean favorite;
    @ColumnInfo(name = "is_shared", defaultValue = "0") public boolean isShared;

    public FreeBoardEntity(@NonNull String boardId, @NonNull String title,
                           long lastOpenedAt, boolean favorite) {
        this.boardId = boardId;
        this.title = title;
        this.lastOpenedAt = lastOpenedAt;
        this.favorite = favorite;
    }
}

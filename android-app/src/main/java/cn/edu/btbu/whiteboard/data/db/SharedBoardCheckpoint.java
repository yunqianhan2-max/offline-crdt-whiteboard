package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.PrimaryKey;

@Entity(tableName = "shared_board_checkpoint",
        foreignKeys = @ForeignKey(entity = FreeBoardEntity.class, parentColumns = "board_id",
                childColumns = "board_id", onDelete = ForeignKey.CASCADE))
public final class SharedBoardCheckpoint {
    @PrimaryKey @NonNull @ColumnInfo(name = "board_id") public final String boardId;
    public final long cursor;
    public final long uploaded;

    public SharedBoardCheckpoint(@NonNull String boardId, long cursor, long uploaded) {
        this.boardId = boardId;
        this.cursor = cursor;
        this.uploaded = uploaded;
    }
}

package cn.edu.btbu.whiteboard.data.db;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

import java.util.List;

@Dao
public interface FreeBoardDao {
    @Query("SELECT * FROM free_board ORDER BY last_opened_at DESC, board_id")
    LiveData<List<FreeBoardEntity>> observeBoards();

    @Query("SELECT * FROM free_board WHERE board_id = :id")
    FreeBoardEntity find(String id);

    @Insert void insert(FreeBoardEntity board);

    @Query("UPDATE free_board SET last_opened_at = :time WHERE board_id = :id")
    void touch(String id, long time);

    @Query("UPDATE free_board SET title = :title WHERE board_id = :id")
    void rename(String id, String title);

    @Query("UPDATE free_board SET favorite = NOT favorite WHERE board_id = :id")
    void toggleFavorite(String id);

    @Query("DELETE FROM free_board WHERE board_id = :id")
    void delete(String id);

    @Query("SELECT * FROM object_operation WHERE board_id = :id ORDER BY counter, device_id")
    List<ObjectOperationEntity> operations(String id);

    @Query("SELECT * FROM object_operation WHERE board_id = :id AND counter > :counter ORDER BY counter, device_id")
    List<ObjectOperationEntity> localOperationsAfter(String id, long counter);

    @Insert void append(List<ObjectOperationEntity> operations);
}

package cn.edu.btbu.whiteboard.data;

import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.VersionStamp;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.DeviceMetaEntity;
import cn.edu.btbu.whiteboard.data.db.FreeBoardDao;
import cn.edu.btbu.whiteboard.data.db.FreeBoardEntity;
import cn.edu.btbu.whiteboard.data.db.ObjectOperationEntity;
import cn.edu.btbu.whiteboard.data.db.SharedBoardCheckpoint;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;

@WorkerThread
public final class FreeBoardRepository {
    private final BoardDatabase db;
    private final FreeBoardDao dao;
    private final android.util.LruCache<String, ObjectBoardState> sharedStates;

    public FreeBoardRepository(BoardDatabase db) {
        this.db = db;
        dao = db.freeBoardDao();
        sharedStates = db.sharedObjectStates();
    }

    public static final class Edit {
        public final String id;
        public final ObjectType type;
        public final Map<ObjectProperty<?>, ?> values;

        public Edit(String id, ObjectType type, Map<ObjectProperty<?>, ?> values) {
            this.id = id;
            this.type = type;
            this.values = Collections.unmodifiableMap(new HashMap<>(values));
        }

        public static Edit create(ObjectType type, Map<ObjectProperty<?>, ?> values) {
            return new Edit(UUID.randomUUID().toString(), type, values);
        }

        public static Edit copy(BoardObject source) {
            Map<ObjectProperty<?>, Object> values = new HashMap<>();
            source.getProperties().forEach((property, register) -> values.put(property, register.getValue()));
            return create(source.getType(), values);
        }
    }

    public FreeBoardEntity create(String title, List<Edit> objects) {
        return BoardDatabase.onWriter(() -> db.runInTransaction(() -> createInTransaction(title, objects)));
    }

    private FreeBoardEntity createInTransaction(String title, List<Edit> objects) {
        FreeBoardEntity board = new FreeBoardEntity(UUID.randomUUID().toString(),
                requireTitle(title), System.currentTimeMillis(), false);
        dao.insert(board);
        append(ObjectBoardState.empty(board.boardId), objects);
        return board;
    }

    public FreeBoardEntity duplicate(String id) {
        return BoardDatabase.onWriter(() -> db.runInTransaction(() -> {
            FreeBoardEntity source = dao.find(id);
            if (source == null) throw new IllegalStateException("Board is gone");
            List<Edit> copies = new ArrayList<>();
            for (BoardObject object : load(id).getVisibleObjects()) copies.add(Edit.copy(object));
            return createInTransaction(source.title + "（副本）", copies);
        }));
    }

    public void rename(String id, String title) {
        dao.rename(id, requireTitle(title));
    }

    public ObjectBoardState load(String id) {
        return replay(ObjectBoardState.empty(id), dao.operations(id));
    }

    private static ObjectBoardState replay(ObjectBoardState state, List<ObjectOperationEntity> rows) {
        List<ObjectDelta> deltas = new ArrayList<>();
        for (ObjectOperationEntity row : rows) deltas.add(ObjectOperationCodec.decode(row));
        return MergeEngine.applyObjects(state, deltas);
    }

    public ObjectBoardState save(ObjectBoardState base, List<Edit> edits) {
        // Every local write allocates a higher counter in the same transaction as the insert.
        return BoardDatabase.onWriter(() -> db.runInTransaction(() -> append(replay(base,
                dao.localOperationsAfter(base.getRoomId(), base.getMaxSeenCounter())), edits)));
    }

    public void openShared(String key) {
        db.runInTransaction(() -> {
            if (dao.find(key) == null) {
                FreeBoardEntity board = new FreeBoardEntity(key, "联网白板", System.currentTimeMillis(), false);
                board.isShared = true;
                dao.insert(board);
                dao.saveCheckpoint(new SharedBoardCheckpoint(key, 0, 0));
            }
        });
    }

    public ObjectBoardState saveShared(String key, Edit edit) {
        return BoardDatabase.onWriter(() -> {
            ObjectBoardState state = db.runInTransaction(
                    () -> append(loadShared(key), Collections.singletonList(edit)));
            sharedStates.put(key, state);
            return state;
        });
    }

    public ObjectBoardState loadShared(String key) {
        return BoardDatabase.onWriter(() -> {
            ObjectBoardState cached = sharedStates.get(key);
            if (cached != null) return cached;
            ObjectBoardState loaded = load(key);
            sharedStates.put(key, loaded);
            return loaded;
        });
    }

    public record Transmission(long cursor, List<ObjectOperationEntity> pending) {}

    public Transmission transmission(String key) {
        return db.runInTransaction(() -> {
            SharedBoardCheckpoint checkpoint = dao.checkpoint(key);
            DeviceMetaEntity meta = db.boardDao().anyDeviceMeta();
            List<ObjectOperationEntity> pending = meta == null ? Collections.emptyList()
                    : dao.pending(key, meta.deviceId, checkpoint.uploaded);
            return new Transmission(checkpoint.cursor, pending);
        });
    }

    public int sharedPending(String key) {
        return db.runInTransaction(() -> {
            DeviceMetaEntity meta = db.boardDao().anyDeviceMeta();
            SharedBoardCheckpoint checkpoint = dao.checkpoint(key);
            return meta == null || checkpoint == null ? 0 : dao.pendingCount(key, meta.deviceId, checkpoint.uploaded);
        });
    }

    public ObjectBoardState receiveShared(String key, long cursor, long uploaded,
                                         List<ObjectOperationEntity> incoming) {
        return BoardDatabase.onWriter(() -> receiveOnWriter(key, cursor, uploaded, incoming));
    }

    private ObjectBoardState receiveOnWriter(String key, long cursor, long uploaded,
                                             List<ObjectOperationEntity> incoming) {
        ObjectBoardState committed = db.runInTransaction(() -> {
            ObjectBoardState current = loadShared(key);
            List<ObjectOperationEntity> missing = new ArrayList<>();
            for (ObjectOperationEntity row : incoming) {
                if (!key.equals(row.boardId)) throw new IllegalArgumentException("Unexpected shared board");
                ObjectOperationEntity existing = dao.operation(key, row.counter, row.deviceId);
                if (existing == null) missing.add(row);
                else if (!ObjectWireCodec.encode(ObjectOperationCodec.decode(existing)).equals(
                        ObjectWireCodec.encode(ObjectOperationCodec.decode(row)))) {
                    throw new IllegalArgumentException("Shared operation payload differs");
                }
            }
            ObjectBoardState state = replay(current, missing);
            dao.append(missing);
            SharedBoardCheckpoint prior = dao.checkpoint(key);
            dao.saveCheckpoint(new SharedBoardCheckpoint(key, Math.max(prior.cursor, cursor),
                    Math.max(prior.uploaded, uploaded)));
            return state;
        });
        sharedStates.put(key, committed);
        return committed;
    }

    private ObjectBoardState append(ObjectBoardState state, List<Edit> edits) {
        if (edits.isEmpty()) return state;
        DeviceMetaEntity meta = db.boardDao().anyDeviceMeta();
        if (meta == null) meta = new DeviceMetaEntity(UUID.randomUUID().toString(), 0, System.currentTimeMillis());
        long counter = Math.max(meta.maxSeenCounter, state.getMaxSeenCounter());
        List<ObjectDelta> deltas = new ArrayList<>(edits.size());
        List<ObjectOperationEntity> rows = new ArrayList<>(edits.size());
        for (Edit edit : edits) {
            counter = Math.addExact(counter, 1);
            VersionStamp version = new VersionStamp(counter, meta.deviceId);
            ObjectDelta delta = edit.type == null
                    ? ObjectDelta.update(state.getRoomId(), edit.id, version, edit.values)
                    : ObjectDelta.create(state.getRoomId(), edit.id, version, edit.type, edit.values);
            deltas.add(delta);
            rows.add(ObjectOperationCodec.encode(delta));
        }
        ObjectBoardState next = MergeEngine.applyObjects(state, deltas);
        dao.append(rows);
        meta.maxSeenCounter = counter;
        db.boardDao().upsertDeviceMeta(meta);
        return next;
    }

    private static String requireTitle(String title) {
        String value = title.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Empty board title");
        return value.length() > 80 ? value.substring(0, 80) : value;
    }
}

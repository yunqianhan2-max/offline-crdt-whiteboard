package cn.edu.btbu.whiteboard.data;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class FreeBoardMigrationTest {
    @Test public void opensVersionOneAndRetainsLegacyInkOutboxAndDrafts() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "migration-" + UUID.randomUUID() + ".db";
        try {
            try (SQLiteDatabase v1 = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)) {
                createVersion(v1, 1);
                v1.execSQL("INSERT INTO room VALUES('42','ABCD23',1,17)");
                v1.execSQL("INSERT INTO stroke VALUES('42','stroke','device',18,-1,6,'[[5,7]]',19)");
                v1.execSQL("INSERT INTO stroke_tombstone VALUES('42','erased','device:20',20)");
                v1.execSQL("INSERT INTO outbox VALUES('42','device:21',21,'ADD','{}','hash',1,0,21)");
                v1.execSQL("INSERT INTO failed_draft VALUES('42','device:22',22,'ADD','{}','reject','reason',22)");
                v1.execSQL("INSERT INTO device_meta VALUES('00000000-0000-0000-0000-000000000042',22,17)");
            }

            String id;
            BoardDatabase db = BoardDatabase.open(context, name);
            try {
                assertEquals("ABCD23", db.boardDao().findRoom("42").roomCode);
                assertEquals("[[5,7]]", read(db, "SELECT points_json FROM stroke"));
                assertEquals("device:20", read(db, "SELECT erased_by_op_id FROM stroke_tombstone"));
                assertEquals("hash", read(db, "SELECT payload_hash FROM outbox"));
                assertEquals("reason", read(db, "SELECT reason FROM failed_draft"));

                FreeBoardRepository store = new FreeBoardRepository(db);
                Map<ObjectProperty<?>, Object> props = new HashMap<>();
                props.put(POSITION, new Position(-320.25f, 890.5f));
                props.put(SIZE, new Size(180.5f, 105.25f));
                props.put(TEXT, "迁移后的便签");
                props.put(VISIBLE, true);
                Edit note = Edit.create(ObjectType.STICKY_NOTE, props);
                id = store.create("迁移白板", Collections.singletonList(note)).boardId;
                ObjectBoardState base = store.load(id);
                assertEquals(23, base.getMaxSeenCounter());
                store.save(base, Collections.singletonList(new Edit(note.id, null, Collections.singletonMap(COLOR, 123))));
                // A second editor saved from the earlier local state must retain the first edit.
                ObjectBoardState merged = store.save(base, Collections.singletonList(
                        new Edit(note.id, null, Collections.singletonMap(TEXT, "并行编辑"))));
                assertEquals(Integer.valueOf(123), merged.getVisibleObjects().get(0).get(COLOR));
            } finally {
                db.close();
            }
            db = BoardDatabase.open(context, name);
            try {
                FreeBoardRepository store = new FreeBoardRepository(db);
                BoardObject note = store.load(id).getVisibleObjects().get(0);
                assertEquals(new Position(-320.25f, 890.5f), note.get(POSITION));
                assertEquals(new Size(180.5f, 105.25f), note.get(SIZE));
                assertEquals("并行编辑", note.get(TEXT));
                String copy = store.duplicate(id).boardId;
                assertNotEquals(note.getObjectId(), store.load(copy).getVisibleObjects().get(0).getObjectId());
                db.freeBoardDao().delete(id);
                assertTrue(db.freeBoardDao().operations(id).isEmpty());
                assertEquals(1, store.load(copy).getVisibleObjects().size());
            } finally {
                db.close();
            }
        } finally {
            context.deleteDatabase(name);
        }
    }

    @Test public void versionThreeKeepsLocalAndSharedObjectHistoryAndAddsIndexes() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "migration-v3-" + UUID.randomUUID() + ".db";
        try {
            try (SQLiteDatabase v3 = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)) {
                createVersion(v3, 3);
                v3.execSQL("INSERT INTO free_board VALUES('local','本地',17,1)");
                v3.execSQL("INSERT INTO free_board VALUES('shared:old:42','在线',18,0)");
                v3.execSQL("INSERT INTO object_operation VALUES('shared:old:42',7,'device','payload')");
                v3.execSQL("INSERT INTO shared_board_checkpoint VALUES('shared:old:42',13,7)");
            }
            BoardDatabase db = BoardDatabase.open(context, name);
            try {
                assertEquals("1", read(db, "SELECT favorite FROM free_board WHERE board_id='local'"));
                assertEquals("0", read(db, "SELECT is_shared FROM free_board WHERE board_id='local'"));
                assertEquals("1", read(db, "SELECT is_shared FROM free_board WHERE board_id='shared:old:42'"));
                assertEquals("payload", db.freeBoardDao().operations("shared:old:42").get(0).payload);
                assertEquals(13L, db.freeBoardDao().checkpoint("shared:old:42").cursor);
                assertEquals("5", read(db, "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name LIKE 'index_%'"));
            } finally {
                db.close();
            }
        } finally {
            context.deleteDatabase(name);
        }
    }

    private static String read(BoardDatabase db, String sql) {
        try (Cursor cursor = db.getOpenHelper().getReadableDatabase().query(sql)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getString(0);
        }
    }

    private static void createVersion(SQLiteDatabase db, int version) throws Exception {
        JSONObject schema;
        try (InputStream stream = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
                .open("cn.edu.btbu.whiteboard.data.db.BoardDatabase/" + version + ".json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1) bytes.write(buffer, 0, count);
            schema = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).getJSONObject("database");
        }
        JSONArray entities = schema.getJSONArray("entities");
        for (int i = 0; i < entities.length(); i++) {
            JSONObject table = entities.getJSONObject(i);
            db.execSQL(table.getString("createSql").replace("${TABLE_NAME}", table.getString("tableName")));
        }
        JSONArray setup = schema.getJSONArray("setupQueries");
        for (int i = 0; i < setup.length(); i++) db.execSQL(setup.getString(i));
        db.setVersion(schema.getInt("version"));
    }
}

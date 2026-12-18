package cn.edu.btbu.whiteboard.data;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;
import cn.edu.btbu.whiteboard.core.VersionStamp;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.ObjectOperationEntity;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class SharedBoardCacheTest {
    @Test public void offlineEditsSurviveReopenAndOnlyConfirmedBatchesClearTheQueue() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "shared-cache-" + UUID.randomUUID() + ".db";
        String key = "shared:test:111";
        BoardDatabase db = BoardDatabase.open(context, name);
        try {
            FreeBoardRepository store = new FreeBoardRepository(db);
            store.openShared(key);
            Map<ObjectProperty<?>, Object> values = new HashMap<>();
            values.put(POSITION, new Position(25, 30));
            values.put(SIZE, new Size(110, 140));
            values.put(TEXT, "离线便签");
            Edit note = Edit.create(ObjectType.STICKY_NOTE, values);
            store.saveShared(key, note);
            assertEquals(1, store.sharedPending(key));
            db.close();

            db = BoardDatabase.open(context, name);
            store = new FreeBoardRepository(db);
            FreeBoardRepository.Transmission failedSend = store.transmission(key);
            assertEquals(0, failedSend.cursor());
            assertEquals(1, failedSend.pending().size());
            ObjectOperationEntity original = failedSend.pending().get(0);
            store.saveShared(key, new Edit(note.id, null, Collections.singletonMap(TEXT, "再次离线编辑")));

            String peer = UUID.randomUUID().toString();
            VersionStamp stamp = new VersionStamp(original.counter + 1, peer);
            ObjectDelta color = ObjectDelta.update(key, note.id, stamp, Collections.singletonMap(COLOR, 0xffd2daff));
            ObjectOperationEntity incoming = new ObjectOperationEntity(key, stamp.getCounter(), peer,
                    ObjectWireCodec.encode(color));
            store.receiveShared(key, 2, original.counter, java.util.Arrays.asList(original, incoming));
            store.receiveShared(key, 2, original.counter, java.util.Arrays.asList(original, incoming));
            assertEquals(1, store.sharedPending(key));
            assertEquals(2, store.transmission(key).cursor());
            var object = store.load(key).getVisibleObjects().get(0);
            assertEquals("再次离线编辑", object.get(TEXT));
            assertEquals(Integer.valueOf(0xffd2daff), object.get(COLOR));
        } finally {
            db.close();
            context.deleteDatabase(name);
        }
    }
}

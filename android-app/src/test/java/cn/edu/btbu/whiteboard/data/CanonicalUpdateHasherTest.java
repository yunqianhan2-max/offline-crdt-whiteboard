package cn.edu.btbu.whiteboard.data;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;

import org.junit.Test;

import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

public class CanonicalUpdateHasherTest {
    private static final String ROOM = "local:ABC234";
    private static final String DEVICE = "10000000-0000-4000-8000-000000000001";
    private static final String FIRST = "10000000-0000-4000-8000-000000000010";
    private static final String SECOND = "10000000-0000-4000-8000-000000000020";
    private final CanonicalUpdateHasher hasher = new CanonicalUpdateHasher();

    @Test
    public void addHashesTheSharedWireEncoding() throws Exception {
        Stroke stroke = new Stroke(FIRST, DEVICE, 7, 0xff193d38, 6,
                Collections.singletonList(new StrokePoint(34, 72)));
        BoardUpdate update = BoardUpdate.add(ROOM, DEVICE + ":7", 7, stroke, null);
        InkStroke wireStroke = new InkStroke(FIRST, DEVICE, 7, stroke.color(), stroke.width(),
                Collections.singletonList(new InkPoint(34, 72)));

        assertEquals(wireHash(InkDelta.add(ROOM, wireStroke)), hasher.hash(update));
    }

    @Test
    public void eraseHashesTheSharedWireEncodingForTheSameOperation() throws Exception {
        BoardUpdate update = BoardUpdate.erase(ROOM, DEVICE + ":8", 8,
                Arrays.asList(SECOND, FIRST, SECOND), null);
        InkDelta delta = InkDelta.erase(ROOM, DEVICE, 8, Arrays.asList(FIRST, SECOND));

        assertEquals(wireHash(delta), hasher.hash(update));
        assertEquals(hasher.hash(update), hasher.hash(update.withPayloadHash(hasher.hash(update))));
    }

    private static String wireHash(InkDelta delta) throws Exception {
        byte[] json = SyncMessageCodec.encodeUpdate(delta).getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json));
    }
}

package cn.edu.btbu.whiteboard.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

import org.junit.Test;

import java.util.Arrays;

/**
 * 张16 配套 · 协议编解码契约测试。
 *
 * <p>用 {@code docs/fixtures/} 的三份样例和韩云倩给出的 ACK 原文做断言，
 * 保证安卓端的字段名、类型、校验规则与冻结协议一致。</p>
 */
public class ProtocolCodecTest {

    private static final String ACK = "{\n"
            + "  \"version\": 1,\n"
            + "  \"type\": \"ACK\",\n"
            + "  \"roomId\": \"42\",\n"
            + "  \"opId\": \"10000000-0000-4000-8000-000000000001:7\"\n"
            + "}";

    private static final String ADD_STROKE = "{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"42\","
            + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\","
            + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"counter\":7,"
            + "\"delta\":{\"kind\":\"ADD\",\"stroke\":{"
            + "\"strokeId\":\"00000000-0000-4000-8000-000000000101\","
            + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"orderCounter\":7,"
            + "\"colorArgb\":-2937041,\"width\":6.5,"
            + "\"points\":[[120,180],[136,192],[145,210]]}}}";

    private static final String ERASE_STROKES = "{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"42\","
            + "\"opId\":\"20000000-0000-4000-8000-000000000002:9\","
            + "\"deviceId\":\"20000000-0000-4000-8000-000000000002\",\"counter\":9,"
            + "\"delta\":{\"kind\":\"ERASE\",\"strokeIds\":["
            + "\"00000000-0000-4000-8000-000000000101\","
            + "\"00000000-0000-4000-8000-000000000103\"]}}";

    private static final String SNAPSHOT = "{\"version\":1,\"type\":\"SNAPSHOT\",\"roomId\":\"42\","
            + "\"state\":{\"strokes\":["
            + "{\"strokeId\":\"00000000-0000-4000-8000-000000000101\","
            + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"orderCounter\":7,"
            + "\"colorArgb\":-2937041,\"width\":6.5,"
            + "\"points\":[[120,180],[136,192],[145,210]]},"
            + "{\"strokeId\":\"00000000-0000-4000-8000-000000000102\","
            + "\"deviceId\":\"20000000-0000-4000-8000-000000000002\",\"orderCounter\":7,"
            + "\"colorArgb\":-15374912,\"width\":4,"
            + "\"points\":[[120,204],[136,192],[152,180]]}],"
            + "\"tombstones\":[\"00000000-0000-4000-8000-000000000101\","
            + "\"00000000-0000-4000-8000-000000000103\"],"
            + "\"maxSeenCounter\":9}}";

    @Test
    public void ackExactlyAsProtocol_hasOnlyRoomAndOpId() throws Exception {
        AckMessage ack = ProtocolCodec.decodeAck(ACK);

        assertEquals("42", ack.roomId());
        assertEquals("10000000-0000-4000-8000-000000000001:7", ack.opId());
        assertNull("协议 ACK 没有 payloadHash，解码后必须是 null", ack.payloadHash());
    }

    @Test
    public void ackWithOptionalHash_stillDecodes() throws Exception {
        String withHash = "{\"version\":1,\"type\":\"ACK\",\"roomId\":\"42\","
                + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\",\"payloadHash\":\"abc123\"}";

        AckMessage ack = ProtocolCodec.decodeAck(withHash);

        assertEquals("abc123", ack.payloadHash());
    }

    @Test
    public void snapshotFixture_decodesStrokesTombstonesAndCounter() throws Exception {
        RoomSnapshot snapshot = ProtocolCodec.decodeSnapshot(SNAPSHOT);

        assertEquals("42", snapshot.roomId());
        assertEquals(1, snapshot.protocolVersion());
        assertEquals(2, snapshot.strokes().size());
        assertEquals(2, snapshot.erasedStrokeIds().size());
        assertEquals(9L, snapshot.maxSeenCounter());
        assertTrue(snapshot.erasedStrokeIds().contains("00000000-0000-4000-8000-000000000101"));

        Stroke first = snapshot.strokes().get(0);
        assertEquals("00000000-0000-4000-8000-000000000101", first.strokeId());
        assertEquals(7L, first.counter());
        assertEquals(-2937041, first.color());
        assertEquals(6.5f, first.width(), 0.0001f);
        assertEquals(3, first.pointCount());
        assertEquals(136f, first.points().get(1).x(), 0.0001f);
        assertEquals(192f, first.points().get(1).y(), 0.0001f);

        Stroke second = snapshot.strokes().get(1);
        assertEquals(-15374912, second.color());
        assertEquals(4f, second.width(), 0.0001f);
    }

    @Test
    public void addStrokeFixture_decodesDelta() throws Exception {
        BoardUpdate update = ProtocolCodec.decodeUpdate(ADD_STROKE);

        assertEquals("42", update.roomId());
        assertEquals("10000000-0000-4000-8000-000000000001:7", update.opId());
        assertEquals(7L, update.counter());
        assertEquals(OpType.ADD, update.type());
        assertNotNull(update.stroke());
        assertEquals("00000000-0000-4000-8000-000000000101", update.stroke().strokeId());
        assertEquals(3, update.stroke().pointCount());
        assertEquals(120f, update.stroke().points().get(0).x(), 0.0001f);
        assertEquals(210f, update.stroke().points().get(2).y(), 0.0001f);
    }

    @Test
    public void eraseFixture_decodesStrokeIds() throws Exception {
        BoardUpdate update = ProtocolCodec.decodeUpdate(ERASE_STROKES);

        assertEquals(OpType.ERASE, update.type());
        assertEquals(2, update.erasedCount());
        assertEquals(Arrays.asList(
                        "00000000-0000-4000-8000-000000000101",
                        "00000000-0000-4000-8000-000000000103"),
                update.erasedStrokeIds());
    }

    @Test
    public void encodeUpdate_roundTripsThroughDecoder() throws Exception {
        BoardUpdate decoded = ProtocolCodec.decodeUpdate(ADD_STROKE);

        String encoded = ProtocolCodec.encodeUpdate(decoded);
        BoardUpdate again = ProtocolCodec.decodeUpdate(encoded);

        assertEquals(decoded.opId(), again.opId());
        assertEquals(decoded.counter(), again.counter());
        assertEquals(OpType.ADD, again.type());
        assertEquals(decoded.stroke().strokeId(), again.stroke().strokeId());
        assertEquals(decoded.stroke().color(), again.stroke().color());
        assertEquals(decoded.stroke().width(), again.stroke().width(), 0.0001f);
        assertEquals(decoded.stroke().points(), again.stroke().points());
    }

    @Test
    public void join_containsRoomAndDevice() throws Exception {
        String join = ProtocolCodec.encodeJoin("42", "10000000-0000-4000-8000-000000000001");

        assertEquals(ProtocolCodec.TYPE_JOIN, ProtocolCodec.messageType(join));
        assertTrue(join.contains("\"roomId\":\"42\""));
        assertTrue(join.contains("\"deviceId\":\"10000000-0000-4000-8000-000000000001\""));
        assertTrue(join.contains("\"version\":1"));
    }

    @Test
    public void coordinates_areRoundedAndClampedOnEncode() throws Exception {
        Stroke stroke = new Stroke("00000000-0000-4000-8000-000000000101",
                "10000000-0000-4000-8000-000000000001", 7L, 0xFF000000, 4f,
                Arrays.asList(new StrokePoint(1001.4f, -3f), new StrokePoint(499.6f, 500.4f)));
        BoardUpdate update = BoardUpdate.add("42",
                "10000000-0000-4000-8000-000000000001:7", 7L, stroke, null);

        BoardUpdate decoded = ProtocolCodec.decodeUpdate(ProtocolCodec.encodeUpdate(update));

        assertEquals(1000f, decoded.stroke().points().get(0).x(), 0.0001f);
        assertEquals(0f, decoded.stroke().points().get(0).y(), 0.0001f);
        assertEquals(500f, decoded.stroke().points().get(1).x(), 0.0001f);
        assertEquals(500f, decoded.stroke().points().get(1).y(), 0.0001f);
    }

    @Test
    public void reject_decodesCodeAndReason() throws Exception {
        String raw = "{\"version\":1,\"type\":\"REJECT\",\"roomId\":\"42\","
                + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\","
                + "\"code\":\"INVALID_COORDINATE\",\"reason\":\"坐标越界\",\"retryable\":false}";

        RejectMessage reject = ProtocolCodec.decodeReject(raw);

        assertEquals("INVALID_COORDINATE", reject.code());
        assertEquals("坐标越界", reject.reason());
        assertTrue(!reject.retryable());
    }

    // ------------------------------------------------------------ 非法报文

    @Test
    public void rejectsUnsupportedVersion() {
        assertTheMessageIsRejected("{\"version\":2,\"type\":\"ACK\",\"roomId\":\"42\","
                + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\"}");
    }

    @Test
    public void rejectsMalformedOpId() {
        assertTheMessageIsRejected("{\"version\":1,\"type\":\"ACK\",\"roomId\":\"42\",\"opId\":\"device:7\"}");
    }

    @Test
    public void rejectsOutOfRangeCoordinates() {
        assertTheMessageIsRejected("{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"42\","
                + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\","
                + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"counter\":7,"
                + "\"delta\":{\"kind\":\"ADD\",\"stroke\":{"
                + "\"strokeId\":\"00000000-0000-4000-8000-000000000101\","
                + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"orderCounter\":7,"
                + "\"colorArgb\":-1,\"width\":4,\"points\":[[1201,180]]}}}");
    }

    @Test
    public void rejectsStrokeDeviceMismatch() {
        assertTheMessageIsRejected("{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"42\","
                + "\"opId\":\"10000000-0000-4000-8000-000000000001:7\","
                + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"counter\":7,"
                + "\"delta\":{\"kind\":\"ADD\",\"stroke\":{"
                + "\"strokeId\":\"00000000-0000-4000-8000-000000000101\","
                + "\"deviceId\":\"20000000-0000-4000-8000-000000000002\",\"orderCounter\":7,"
                + "\"colorArgb\":-1,\"width\":4,\"points\":[[100,180]]}}}");
    }

    @Test
    public void rejectsSnapshotWhoseCounterMissesStrokes() {
        assertTheMessageIsRejected("{\"version\":1,\"type\":\"SNAPSHOT\",\"roomId\":\"42\","
                + "\"state\":{\"strokes\":[{"
                + "\"strokeId\":\"00000000-0000-4000-8000-000000000101\","
                + "\"deviceId\":\"10000000-0000-4000-8000-000000000001\",\"orderCounter\":7,"
                + "\"colorArgb\":-1,\"width\":4,\"points\":[[100,180]]}],"
                + "\"tombstones\":[],\"maxSeenCounter\":3}}");
    }

    private static void assertTheMessageIsRejected(String raw) {
        try {
            ProtocolCodec.decodeUpdate(raw);
            ProtocolCodec.decodeSnapshot(raw);
            ProtocolCodec.decodeAck(raw);
            fail("应当抛出 ProtocolException: " + raw);
        } catch (ProtocolException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}

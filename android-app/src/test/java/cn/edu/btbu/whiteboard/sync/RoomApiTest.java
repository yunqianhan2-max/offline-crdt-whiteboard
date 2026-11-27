package cn.edu.btbu.whiteboard.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/**
 * 张13 · RoomApi 的解析与校验测试（纯 JVM，不联网）。
 *
 * <p>覆盖：房间码格式（与服务端 {@code RoomService} 的正则一致）、
 * 成功响应解析、错误响应解析、非 JSON 错误体兜底。</p>
 */
public class RoomApiTest {

    @Test
    public void validCodes_acceptedInAnyCase() {
        assertTrue(RoomApi.isValidCode("ABC234"));
        assertTrue(RoomApi.isValidCode("abc234"));
        assertTrue(RoomApi.isValidCode("ABCDEF"));
        assertTrue(RoomApi.isValidCode(" 234567 "));
    }

    @Test
    public void ambiguousOrWrongLengthCodes_rejected() {
        assertFalse("含 1 应拒绝", RoomApi.isValidCode("ABCDE1"));
        assertFalse("含 0 应拒绝", RoomApi.isValidCode("ABCDE0"));
        assertFalse("含 I 应拒绝", RoomApi.isValidCode("ABCDEI"));
        assertFalse("含 O 应拒绝", RoomApi.isValidCode("ABCDEO"));
        assertFalse("5 位应拒绝", RoomApi.isValidCode("ABC23"));
        assertFalse("7 位应拒绝", RoomApi.isValidCode("ABC2345"));
        assertFalse("带符号应拒绝", RoomApi.isValidCode("ABC-23"));
        assertFalse("null 应拒绝", RoomApi.isValidCode(null));
        assertFalse("空串应拒绝", RoomApi.isValidCode(""));
    }

    @Test
    public void parseRoom_readsIdAndCode() {
        RoomApi.RoomInfo room = RoomApi.parseRoom("{\"roomId\":\"42\",\"roomCode\":\"ABC234\"}");

        assertEquals("42", room.roomId());
        assertEquals("ABC234", room.roomCode());
    }

    @Test
    public void parseRoom_rejectsMissingFields() {
        try {
            RoomApi.parseRoom("{\"roomId\":\"42\"}");
            fail("缺 roomCode 应当报错");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void parseError_readsServerCode() {
        RoomApi.RoomError error = RoomApi.parseError(
                "{\"code\":\"ROOM_NOT_FOUND\",\"message\":\"Room code does not exist\"}", 404);

        assertEquals("ROOM_NOT_FOUND", error.code());
        assertEquals("Room code does not exist", error.message());
        assertEquals(404, error.httpStatus());
    }

    @Test
    public void parseError_fallsBackToHttpStatus() {
        RoomApi.RoomError error = RoomApi.parseError("<html>502</html>", 502);

        assertEquals("HTTP_502", error.code());
        assertEquals(502, error.httpStatus());
        assertNotNull(error.message());
    }
}

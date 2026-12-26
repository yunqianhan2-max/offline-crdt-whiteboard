package cn.edu.btbu.whiteboard;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class ServerAddressTest {
    @Test public void convertsServerOrigins() {
        assertEquals("ws://10.0.2.2:8080/ws/board",
                WhiteboardApp.syncUrl(" http://10.0.2.2:8080/// "));
        assertEquals("wss://example.com/ws/board", WhiteboardApp.syncUrl("https://example.com/"));
    }

    @Test public void rejectsInvalidOrigins() {
        assertThrows(IllegalArgumentException.class, () -> WhiteboardApp.syncUrl("ftp://example.com"));
        assertThrows(IllegalArgumentException.class, () -> WhiteboardApp.syncUrl("https://"));
        assertThrows(IllegalArgumentException.class, () -> WhiteboardApp.syncUrl("https://example.com/path"));
    }
}

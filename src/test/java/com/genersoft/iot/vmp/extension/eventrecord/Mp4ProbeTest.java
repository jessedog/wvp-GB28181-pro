package com.genersoft.iot.vmp.extension.eventrecord;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class Mp4ProbeTest {
    private byte[] sample(int version) {
        ByteBuffer b = ByteBuffer.allocate(256);
        b.putInt(16).putInt(0x66747970);
        b.position(16);
        b.putInt(8).putInt(0x66726565);
        b.putInt(152).putInt(0x6d646174);
        b.position(176);
        b.putInt(80).putInt(0x6d6f6f76);
        b.putInt(72).putInt(0x6d766864).put((byte)version);
        if (version == 0) b.position(204).putInt(1000).putInt(6614);
        else b.position(212).putInt(90000).putLong(2700000);
        return b.array();
    }

    private Mp4Probe.Result inspect(byte[] bytes) throws IOException {
        return Mp4Probe.inspect(offset -> new Mp4Probe.Block(bytes.length,
                Arrays.copyOfRange(bytes, (int)offset, Math.min((int)offset + 64, bytes.length))));
    }

    @Test
    void readsVersionZeroAndOne() throws IOException {
        assertEquals(6614, inspect(sample(0)).durationMs());
        assertEquals(30000, inspect(sample(1)).durationMs());
    }

    @Test
    void partialFileOrInvalidBoxDoesNotCountAsComplete() {
        byte[] bytes = sample(0);
        assertThrows(IOException.class, () -> inspect(Arrays.copyOf(bytes, 176)));
        assertThrows(IOException.class, () -> inspect(Arrays.copyOf(bytes, 254)));
        ByteBuffer.wrap(bytes).putInt(24, 0);
        assertThrows(IOException.class, () -> inspect(bytes));
        assertThrows(IOException.class, () -> Mp4Probe.inspect(offset ->
                new Mp4Probe.Block(256 + offset, Arrays.copyOfRange(bytes, (int)offset, (int)offset + 64))));
    }

    @Test
    void invalidRangeNeverContactsMediaServer() throws IOException {
        var row = new EventRecord();
        row.setFileBytes(300L);
        for (String range : new String[]{"bytes=900-", "bytes=0-9,20-29", "bytes=3-2"}) {
            var response = new MockHttpServletResponse();
            new ZlmEventClient().play(null, row, range, response);
            assertEquals(416, response.getStatus());
            assertEquals("bytes */300", response.getHeader("Content-Range"));
        }
    }
}

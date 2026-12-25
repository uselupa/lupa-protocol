package dev.lupa.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import org.junit.jupiter.api.Test;

class ProcessesTest {
    @Test
    void aFailureIsSaidInWords() {
        assertEquals("connection refused", Processes.words(new java.net.ConnectException()));
        assertEquals("access denied: /tmp/lupa-agent.jar", Processes.words(new AccessDeniedException("/tmp/lupa-agent.jar")));
        assertEquals("No space left on device", Processes.words(new IOException("No space left on device")));
        assertEquals("illegal state", Processes.words(new java.lang.reflect.InvocationTargetException(new IllegalStateException())));
    }
}

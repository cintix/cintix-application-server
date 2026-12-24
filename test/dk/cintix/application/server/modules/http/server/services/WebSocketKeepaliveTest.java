package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.TestSupport;

/**
 * Guards the keepalive timeout boundary: an unanswered ping must be
 * detected after 10 seconds, not delayed until the next 30-second sweep.
 */
public class WebSocketKeepaliveTest {

    public void runAll() {
        isPingUnanswered_onlyAfterTenSeconds();
        answeredPing_isNotUnanswered();
    }

    public void isPingUnanswered_onlyAfterTenSeconds() {
        // Arrange
        long ping = 1_000L;

        // Act / Assert — no outstanding ping
        TestSupport.assertFalse(
                WebSocketService.isPingUnanswered(ping + 5_000L, ping, ping),
                "A connection with no outstanding ping is not stale");

        // Act / Assert — just before the timeout
        TestSupport.assertFalse(
                WebSocketService.isPingUnanswered(ping + 9_999L, ping, ping - 1),
                "Ping must not be considered unanswered before 10 seconds");

        // Act / Assert — at the timeout
        TestSupport.assertTrue(
                WebSocketService.isPingUnanswered(ping + 10_000L, ping, ping - 1),
                "Ping must be considered unanswered after 10 seconds");
    }

    public void answeredPing_isNotUnanswered() {
        // Arrange
        long ping = 1_000L;

        // Act
        boolean unanswered = WebSocketService.isPingUnanswered(ping + 60_000L, ping, ping + 100L);

        // Assert
        TestSupport.assertFalse(unanswered, "A pong received after the ping clears the timeout");
    }
}

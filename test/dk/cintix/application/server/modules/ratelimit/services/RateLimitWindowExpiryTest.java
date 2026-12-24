package dk.cintix.application.server.modules.ratelimit.services;

import dk.cintix.application.server.TestSupport;

/**
 * Guards rate-limit cleanup: windows must be removed based on their own
 * configured window length, not a fixed 10-minute threshold.
 */
public class RateLimitWindowExpiryTest {

    public void runAll() {
        longWindow_isNotExpiredAfterTenMinutes();
        shortWindow_isExpiredAfterItsWindow();
        freshWindow_isNotExpired();
    }

    public void longWindow_isNotExpiredAfterTenMinutes() {
        // Arrange — a one-hour window that has been idle for 11 minutes
        long now = 1_000_000_000L;
        long startedAt = now - 11 * 60_000L;

        // Act
        boolean expired = RateLimitModuleService.isWindowExpired(startedAt, 3_600_000L, now);

        // Assert — resetting it here would let clients burst again every 11 minutes
        TestSupport.assertFalse(expired, "A one-hour window must not expire after 11 minutes");
    }

    public void shortWindow_isExpiredAfterItsWindow() {
        // Arrange — a 60-second window started 61 seconds ago
        long now = 1_000_000_000L;
        long startedAt = now - 61_000L;

        // Act
        boolean expired = RateLimitModuleService.isWindowExpired(startedAt, 60_000L, now);

        // Assert
        TestSupport.assertTrue(expired, "A window past its configured length must expire");
    }

    public void freshWindow_isNotExpired() {
        // Arrange
        long now = 1_000_000_000L;

        // Act / Assert
        TestSupport.assertFalse(RateLimitModuleService.isWindowExpired(now - 1_000L, 60_000L, now),
                "A recently started window must remain");
        TestSupport.assertFalse(RateLimitModuleService.isWindowExpired(0L, 60_000L, now),
                "A window that has not started must remain");
    }
}

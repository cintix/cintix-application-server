package dk.cintix.application.server.io.cache;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.Cache;
import dk.cintix.application.server.infrastructure.CacheType;
import java.util.List;

public class CacheTest {

    public void runAll() throws Exception {
        cache_storesAndReturnsValue();
        cache_expiresDynamicEntriesAfterTtl();
        cache_keepsStaticEntriesAfterTtl();
        cache_getAllReturnsStoredValues();
        cache_getAllExcludesExpiredEntries();
        cache_getDoesNotReturnExpiredEntryWithoutExplicitCleanup();
        cache_putHandlesZeroMaxItems();
        cache_putHandlesNullKeyAtCapacity();
        cache_renewAndAgeHandleMissingKey();
        cache_cleanupNoExpiryLeavesEntries();
    }

    public void cache_storesAndReturnsValue() {
        // Arrange
        Cache<String, Integer> cache = new Cache<>(1000L, 10);

        // Act
        cache.put("a", 10, CacheType.DYNAMIC);
        Integer value = cache.get("a");

        // Assert
        TestSupport.assertEquals(Integer.valueOf(10), value, "Cache lookup failed");
        TestSupport.assertTrue(cache.contains("a"), "Cache should contain inserted key");
    }

    public void cache_expiresDynamicEntriesAfterTtl() throws Exception {
        // Arrange
        Cache<String, String> cache = new Cache<>(10L, 10);
        cache.put("ephemeral", "value", CacheType.DYNAMIC);

        // Act
        Thread.sleep(120L);
        cache.cleanup();
        String value = cache.get("ephemeral");

        // Assert
        TestSupport.assertNull(value, "Dynamic cache entry should expire");
        TestSupport.assertFalse(cache.contains("ephemeral"), "Expired key should be removed");
    }

    public void cache_keepsStaticEntriesAfterTtl() throws Exception {
        // Arrange
        Cache<String, String> cache = new Cache<>(10L, 10);
        cache.put("static", "value", CacheType.STATIC);

        // Act
        Thread.sleep(30L);
        String value = cache.get("static");

        // Assert
        TestSupport.assertEquals("value", value, "Static cache entry should not expire");
    }

    public void cache_getAllReturnsStoredValues() {
        // Arrange
        Cache<String, String> cache = new Cache<>(1000L, 10);
        cache.put("a", "A", CacheType.DYNAMIC);
        cache.put("b", "B", CacheType.DYNAMIC);

        // Act
        List<String> values = cache.getAll();

        // Assert
        TestSupport.assertEquals(2, values.size(), "Unexpected getAll size");
        TestSupport.assertTrue(values.contains("A"), "Missing value A");
        TestSupport.assertTrue(values.contains("B"), "Missing value B");
    }

    public void cache_getAllExcludesExpiredEntries() throws Exception {
        // Arrange
        Cache<String, String> cache = new Cache<>(10L, 10);
        cache.put("expired", "OLD", CacheType.DYNAMIC);
        cache.put("static", "KEEP", CacheType.STATIC);

        // Act
        Thread.sleep(120L);
        List<String> values = cache.getAll();

        // Assert
        TestSupport.assertEquals(1, values.size(), "getAll must exclude expired entries: " + values);
        TestSupport.assertEquals("KEEP", values.get(0), "getAll must keep static entries");
        TestSupport.assertEquals(1, cache.size(), "Expired entry should be removed by getAll");
    }

    public void cache_getDoesNotReturnExpiredEntryWithoutExplicitCleanup() throws Exception {
        // Arrange
        Cache<String, String> cache = new Cache<>(10L, 10);
        cache.put("ephemeral", "value", CacheType.DYNAMIC);

        // Act
        Thread.sleep(120L);
        String value = cache.get("ephemeral");
        boolean present = cache.contains("ephemeral");

        // Assert
        TestSupport.assertNull(value, "Expired entry must not be returned without explicit cleanup");
        TestSupport.assertFalse(present, "Expired key must not be reported as present");
    }

    public void cache_putHandlesZeroMaxItems() {
        // Arrange
        Cache<String, String> cache = new Cache<>(1000L, 0);

        // Act
        cache.put("a", "A", CacheType.DYNAMIC);
        cache.put("b", "B", CacheType.DYNAMIC);

        // Assert
        TestSupport.assertTrue(cache.size() <= 1, "Cache must keep at most one item when maxItems is 0");
        TestSupport.assertEquals("B", cache.get("b"), "Most recent item should be stored");
    }

    public void cache_putHandlesNullKeyAtCapacity() {
        // Arrange
        Cache<String, String> cache = new Cache<>(1000L, 1);
        cache.put("a", "A", CacheType.DYNAMIC);

        // Act
        cache.put(null, "null-value", CacheType.DYNAMIC);

        // Assert
        TestSupport.assertEquals("null-value", cache.get(null), "Null key should be storable");
    }

    public void cache_renewAndAgeHandleMissingKey() {
        // Arrange
        Cache<String, String> cache = new Cache<>(1000L, 10);

        // Act / Assert — must not throw on missing key
        cache.renew("missing");
        TestSupport.assertEquals(-1L, cache.getCacheTimeInSeconds("missing"),
                "Missing key age should be -1");
    }

    public void cache_cleanupNoExpiryLeavesEntries() throws Exception {
        // Arrange — the no-expiry constructor (timeToLive = -1)
        Cache<String, String> cache = new Cache<>(10);
        cache.put("forever", "value", CacheType.DYNAMIC);

        // Act
        Thread.sleep(30L);
        cache.cleanup();

        // Assert
        TestSupport.assertEquals("value", cache.get("forever"),
                "A cache without expiry must keep its entries");
    }
}

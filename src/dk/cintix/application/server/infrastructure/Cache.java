package dk.cintix.application.server.infrastructure;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 *
 * @author migo
 */
public class Cache<K, T> {

    private static final long MAX_CLEANUP_INTERVAL_MS = 1000L;

    private final long timeToLive;
    private final int maxItems;
    private final LinkedHashMap<K, CacheObject> cacheMap;
    private long lastCleanupAt;

    public Cache(int maxItems) {
        timeToLive = -1;
        this.maxItems = normalizeMaxItems(maxItems);
        cacheMap = new LinkedHashMap<>(this.maxItems);
    }

    public Cache(long timeToLive) {
        this.timeToLive = timeToLive;
        maxItems = 10000;
        cacheMap = new LinkedHashMap<>(maxItems);
    }

    public Cache(long timeToLive, int maxItems) {
        this.timeToLive = timeToLive;
        this.maxItems = normalizeMaxItems(maxItems);
        cacheMap = new LinkedHashMap<>(this.maxItems);
    }

    private static int normalizeMaxItems(int maxItems) {
        return maxItems < 1 ? 1 : maxItems;
    }

    /**
     * gets all valid items in the map
     *
     * @return
     */
    public List<T> getAll() {
        synchronized (cacheMap) {
            long now = System.currentTimeMillis();
            List<T> list = new ArrayList<>();
            Iterator<CacheObject> iterator = cacheMap.values().iterator();
            while (iterator.hasNext()) {
                CacheObject instance = iterator.next();
                if (isExpired(instance, now)) {
                    iterator.remove();
                } else {
                    list.add(instance.getObjecT());
                }
            }
            if (timeToLive != -1) {
                lastCleanupAt = now;
            }
            return list;
        }
    }

    /**
     * Store InMemory Object in cache
     *
     * @param key
     * @param value
     */
    public void put(K key, T value, CacheType type) {
        synchronized (cacheMap) {
            if (!cacheMap.containsKey(key)) {
                while (cacheMap.size() >= maxItems) {
                    Iterator<K> iterator = cacheMap.keySet().iterator();
                    if (!iterator.hasNext()) {
                        break;
                    }
                    iterator.next();
                    iterator.remove();
                }
            }
            cacheMap.put(key, new CacheObject(value, type));
        }
    }

    /**
     *
     * Access InMemory Object from cache
     *
     * @param key
     * @return Generic value
     */
    public T get(K key) {
        CacheObject c;
        long now = System.currentTimeMillis();
        synchronized (cacheMap) {
            c = cacheMap.get(key);
            if (c != null && isExpired(c, now)) {
                cacheMap.remove(key);
                c = null;
            }
            maybeCleanupLocked(now);
        }
        return c == null ? null : c.getObjecT();
    }

    /**
     * Conatains key
     *
     * @param key
     * @return
     */
    public boolean contains(K key) {
        synchronized (cacheMap) {
            long now = System.currentTimeMillis();
            CacheObject c = cacheMap.get(key);
            if (c != null && isExpired(c, now)) {
                cacheMap.remove(key);
                c = null;
            }
            maybeCleanupLocked(now);
            return c != null;
        }
    }

    /**
     * Renew key in cache
     *
     * @param key
     */
    public void renew(K key) {
        synchronized (cacheMap) {
            CacheObject cacheObject = cacheMap.get(key);
            if (cacheObject == null) {
                return;
            }
            cacheObject.createdAt = System.currentTimeMillis();
            cacheMap.put(key, cacheObject);
        }
    }

    /**
     * Remove InMemory Object
     *
     * @param key
     */
    public void remove(K key) {
        synchronized (cacheMap) {
            cacheMap.remove(key);
        }
    }

    /**
     * Get items count from InMemory
     *
     * @return size
     */
    public int size() {
        synchronized (cacheMap) {
            return cacheMap.size();
        }
    }

    /**
     * Returns cachetime
     *
     * @param key
     * @return
     */
    public long getCacheTimeInSeconds(K key) {
        synchronized (cacheMap) {
            CacheObject cacheObject = cacheMap.get(key);
            if (cacheObject == null) {
                return -1L;
            }
            long time = System.currentTimeMillis() - cacheObject.createdAt;
            return time / 1000;
        }
    }

    private boolean isExpired(CacheObject c, long now) {
        return c.type != CacheType.STATIC && timeToLive != -1 && now > timeToLive + c.createdAt;
    }

    /** Must be called with {@code cacheMap} held. */
    private void sweepExpiredLocked(long now) {
        Iterator<CacheObject> iterator = cacheMap.values().iterator();
        while (iterator.hasNext()) {
            if (isExpired(iterator.next(), now)) {
                iterator.remove();
            }
        }
    }

    /**
     * Runs a full sweep at most once per second (or once per TTL when the TTL
     * is shorter) so reads stay O(1) instead of scanning the whole map.
     * Must be called with {@code cacheMap} held.
     */
    private void maybeCleanupLocked(long now) {
        if (timeToLive == -1) {
            return;
        }
        long interval = Math.min(MAX_CLEANUP_INTERVAL_MS, Math.max(1L, timeToLive));
        if (now - lastCleanupAt < interval) {
            return;
        }
        lastCleanupAt = now;
        sweepExpiredLocked(now);
    }

    /**
     * Remove all expired Objects from the InMemory Cache
     */
    public void cleanup() {
        if (timeToLive == -1) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (cacheMap) {
            sweepExpiredLocked(now);
            lastCleanupAt = now;
        }
    }

    /**
     * Clear cache
     */
    public void clear() {
        synchronized (cacheMap) {
            cacheMap.clear();
        }
    }

    protected class CacheObject {

        private long createdAt = System.currentTimeMillis();
        private final T objecT;
        private final CacheType type;

        public CacheObject(T objecT, CacheType type) {
            this.objecT = objecT;
            this.type = type;
        }

        public long getCreatedAt() {
            return createdAt;
        }

        public T getObjecT() {
            return objecT;
        }

    }
}

package com.example.springapp.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.core.NestedExceptionUtils;

/**
 * Logs cache errors instead of throwing them: a cache problem (for example Redis is down) never fails a
 * request. A failed evict or clear is logged as ERROR, because an old entry can then be served until it expires.
 */
@Slf4j
public class FallThroughCacheErrorHandler implements CacheErrorHandler {

    @Override
    public void handleCacheGetError(RuntimeException exception, Cache cache, Object key) {
        log.warn("Cache '{}': get of key '{}' failed, reading from the database instead: {}", cache.getName(), key,
                describe(exception));
        log.debug("Cache get failure", exception);
    }

    @Override
    public void handleCachePutError(RuntimeException exception, Cache cache, Object key, Object value) {
        log.warn("Cache '{}': put of key '{}' failed, result not cached: {}", cache.getName(), key,
                describe(exception));
        log.debug("Cache put failure", exception);
    }

    @Override
    public void handleCacheEvictError(RuntimeException exception, Cache cache, Object key) {
        log.error("Cache '{}': evict of key '{}' failed, a stale entry may be served until it expires: {}",
                cache.getName(), key, describe(exception));
        log.debug("Cache evict failure", exception);
    }

    @Override
    public void handleCacheClearError(RuntimeException exception, Cache cache) {
        log.error("Cache '{}': clear failed, stale entries may be served until they expire: {}", cache.getName(),
                describe(exception));
        log.debug("Cache clear failure", exception);
    }

    /** The error and, when there is one, its root cause, for the log line. */
    static String describe(RuntimeException exception) {
        Throwable rootCause = NestedExceptionUtils.getMostSpecificCause(exception);
        if (rootCause == exception) {
            // there is no deeper cause
            return exception.toString();
        }
        return exception + " (cause: " + rootCause + ")";
    }
}

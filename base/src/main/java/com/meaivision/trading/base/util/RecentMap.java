package com.meaivision.trading.base.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What a program that runs for months remembers about its latest orders, without growing for ever.
 * Safe to use from several threads.
 */
public final class RecentMap<K, V> {

  private static final int CAPACITY = 10_000;

  private final Map<K, V> entries =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
          return size() > CAPACITY;
        }
      };

  public synchronized void put(K key, V value) {
    entries.put(key, value);
  }

  public synchronized Optional<V> get(K key) {
    return Optional.ofNullable(entries.get(key));
  }
}

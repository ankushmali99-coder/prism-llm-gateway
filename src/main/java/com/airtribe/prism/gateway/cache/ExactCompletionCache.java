package com.airtribe.prism.gateway.cache;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

@Component
public class ExactCompletionCache {

	static final int MAX_ENTRIES = 256;

	private final Map<String, Entry> entries = Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
			return size() > MAX_ENTRIES;
		}
	});

	public Optional<Entry> get(String key) {
		return Optional.ofNullable(entries.get(key));
	}

	public void put(String key, Entry entry) {
		entries.put(key, entry);
	}

	public void clear() {
		entries.clear();
	}

	public record Entry(String body, String provider) {
	}

}

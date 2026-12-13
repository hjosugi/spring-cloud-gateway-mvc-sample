package io.github.hjosugi.sampleapi.capture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps the most recent captures in memory, grouped by the id the caller chose. */
public class CaptureStore {

    private final int maxRequestsPerId;

    private final Map<String, List<CapturedRequest>> captures;

    public CaptureStore(int maxIds, int maxRequestsPerId) {
        this.maxRequestsPerId = maxRequestsPerId;
        this.captures = new LinkedHashMap<>(256, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, List<CapturedRequest>> eldest) {
                return size() > maxIds;
            }
        };
    }

    public synchronized void add(String id, CapturedRequest request) {
        List<CapturedRequest> requests = captures.computeIfAbsent(id, key -> new ArrayList<>());
        if (requests.size() < maxRequestsPerId) {
            requests.add(request);
        }
    }

    public synchronized List<CapturedRequest> get(String id) {
        return List.copyOf(captures.getOrDefault(id, List.of()));
    }

    public synchronized void remove(String id) {
        captures.remove(id);
    }
}

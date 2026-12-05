package com.netguardian.monitoring.service;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-Sent Events fan-out for GET /monitoring/stream. Producers (the polling pipeline, phase 4) call
 * {@link #publish}; a heartbeat comment every 20 s keeps proxies from closing idle connections.
 */
@Component
public class EventStream {

    private static final Logger log = LoggerFactory.getLogger(EventStream.class);
    private static final int MAX_SUBSCRIBERS = 500;
    private final Set<SseEmitter> emitters = new CopyOnWriteArraySet<>();

    public SseEmitter subscribe() {
        if (emitters.size() >= MAX_SUBSCRIBERS) throw new IllegalStateException("Too many stream subscribers");
        SseEmitter e = new SseEmitter(0L);
        e.onCompletion(() -> emitters.remove(e));
        e.onTimeout(() -> emitters.remove(e));
        e.onError(t -> emitters.remove(e));
        emitters.add(e);
        return e;
    }

    /** Sends {@code data: <json>} — the event type travels inside the payload (see StreamEvent in the API contract). */
    public void publish(Map<String, Object> event) {
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().data(event, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                emitters.remove(e);
            }
        }
    }

    @Scheduled(fixedDelay = 20_000)
    void heartbeat() {
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().comment("keep-alive"));
            } catch (IOException | IllegalStateException ex) {
                emitters.remove(e);
            }
        }
        if (!emitters.isEmpty()) log.debug("SSE subscribers: {}", emitters.size());
    }

    public int subscribers() {
        return emitters.size();
    }
}

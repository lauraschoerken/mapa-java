package com.mapapersonal.config;

import jakarta.servlet.http.*;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
public class ActiveSessions implements HttpSessionListener {
    private final Set<HttpSession> sessions = ConcurrentHashMap.newKeySet();
    @Bean ServletListenerRegistrationBean<ActiveSessions> sessionsListener() { return new ServletListenerRegistrationBean<>(this); }
    @Override public void sessionCreated(HttpSessionEvent event) { sessions.add(event.getSession()); }
    @Override public void sessionDestroyed(HttpSessionEvent event) { sessions.remove(event.getSession()); }
    public void invalidateAll() {
        for (HttpSession session : Set.copyOf(sessions)) {
            synchronized (session) {
                if (sessions.contains(session)) session.invalidate();
            }
        }
    }
}

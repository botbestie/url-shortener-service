package com.example.shortener.analytics;

import com.example.shortener.url.repository.ShortUrlRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ClickEventListener {

    private static final Logger log = LoggerFactory.getLogger(ClickEventListener.class);

    private final ShortUrlRepository repository;

    @Async
    @Transactional
    @EventListener
    public void onClickRecorded(ClickRecordedEvent event) {
        int updated = repository.recordClick(event.shortCode(), event.accessedAt());
        if (updated == 0) {
            // Should be rare (e.g. the row was deleted between the redirect and this
            // async update running); not worth failing anything over, just log it.
            log.warn("recordClick affected 0 rows for shortCode={}", event.shortCode());
        }
    }
}

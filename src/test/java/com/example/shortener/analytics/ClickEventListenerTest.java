package com.example.shortener.analytics;

import com.example.shortener.url.repository.ShortUrlRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit-level coverage of the listener's own logic (what it does with the
 * affected-row count), separate from proving it actually runs off-thread
 * and doesn't block the redirect - that end-to-end behavior is covered by
 * UrlLifecycleIntegrationTest polling for the click count to land
 * asynchronously. @Async is Spring proxy behavior, not something a plain
 * Mockito unit test of this class can exercise meaningfully.
 */
@ExtendWith(MockitoExtension.class)
class ClickEventListenerTest {

    @Mock
    private ShortUrlRepository repository;

    @Test
    void recordsClickAndDoesNotThrowWhenRowIsUpdated() {
        when(repository.recordClick(eq("abc1234"), any(Instant.class))).thenReturn(1);
        ClickEventListener underTest = new ClickEventListener(repository);

        assertThatCode(() -> underTest.onClickRecorded(new ClickRecordedEvent("abc1234", Instant.now())))
                .doesNotThrowAnyException();

        verify(repository).recordClick(eq("abc1234"), any(Instant.class));
    }

    @Test
    void doesNotThrowWhenNoRowWasAffected() {
        // e.g. the short_url row was deleted between the redirect and this async update running.
        when(repository.recordClick(eq("gone0001"), any(Instant.class))).thenReturn(0);
        ClickEventListener underTest = new ClickEventListener(repository);

        assertThatCode(() -> underTest.onClickRecorded(new ClickRecordedEvent("gone0001", Instant.now())))
                .doesNotThrowAnyException();
    }
}

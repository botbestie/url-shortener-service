package com.example.shortener.url.repository;

import com.example.shortener.AbstractIntegrationTest;
import com.example.shortener.url.entity.ShortUrl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the claim in ShortUrlRepository's Javadoc: recordClick's atomic
 * bulk UPDATE avoids lost updates under real concurrency, which the
 * mocked-repository UrlServiceTest cannot demonstrate (it only proves the
 * method is called, not that concurrent writers don't clobber each other).
 * Runs directly against the repository, real Postgres, no HTTP layer -
 * the thing under test is the SQL statement's atomicity, not the redirect
 * or async-listener plumbing around it.
 */
@SpringBootTest
class ShortUrlRepositoryConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final int CONCURRENT_CLICKS = 50;

    @Autowired
    private ShortUrlRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void concurrentRecordClickCallsForTheSameShortCodeLoseNoIncrements() throws Exception {
        ShortUrl entity = ShortUrl.builder()
                .shortCode("concur1")
                .originalUrl("https://example.com/concurrency")
                .ownerId("owner-concurrency")
                .build();
        repository.saveAndFlush(entity);

        // recordClick has no @Transactional of its own - by design, it relies on a
        // surrounding transaction from its caller (ClickEventListener, in production).
        // Calling it directly from a test needs the same, via TransactionTemplate.
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch ready = new CountDownLatch(CONCURRENT_CLICKS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < CONCURRENT_CLICKS; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    awaitUninterruptibly(start);
                    return txTemplate.execute(status -> repository.recordClick("concur1", Instant.now()));
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            // Surface any exception a worker threw rather than letting the executor swallow it.
            for (Future<Integer> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(1);
            }
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        ShortUrl updated = repository.findByShortCode("concur1").orElseThrow();
        assertThat(updated.getClickCount()).isEqualTo(CONCURRENT_CLICKS);
    }

    private void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

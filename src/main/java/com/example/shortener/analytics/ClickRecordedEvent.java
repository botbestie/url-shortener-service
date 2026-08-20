package com.example.shortener.analytics;

import java.time.Instant;

/**
 * Published (not thrown/extended from ApplicationEvent - plain POJO events
 * via ApplicationEventPublisher.publishEvent(Object) are the modern,
 * non-deprecated Spring idiom) whenever a redirect is served. Consumed
 * asynchronously by ClickEventListener so the redirect response is never
 * blocked on analytics bookkeeping.
 *
 * <p>At larger scale this record is exactly the shape you'd instead publish
 * to a Kafka topic or SQS queue; swapping the in-process listener for a
 * message-broker consumer would not require changing anything upstream of
 * this event being published.
 */
public record ClickRecordedEvent(String shortCode, Instant accessedAt) {
}

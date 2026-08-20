package com.example.shortener.url.service;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ShortCodeGeneratorTest {

    private final ShortCodeGenerator generator = new ShortCodeGenerator();

    @Test
    void generatesCodeOfRequestedLength() {
        String code = generator.generate(7);
        assertThat(code).hasSize(7);
    }

    @Test
    void generatesOnlyBase62Characters() {
        String code = generator.generate(50);
        assertThat(code).matches("^[A-Za-z0-9]+$");
    }

    @Test
    void generatesDistinctCodesAcrossManyInvocations() {
        Set<String> codes = new HashSet<>();
        IntStream.range(0, 1000).forEach(i -> codes.add(generator.generate(10)));
        // Extremely unlikely to collide at length 10 across 1000 samples; a
        // duplicate here would indicate a broken/non-random generator, not bad luck.
        assertThat(codes).hasSize(1000);
    }
}

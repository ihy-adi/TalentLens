package com.talentlens.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.talentlens.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ETagsTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "*", "\"3\"", "\"1\", \"3\""})
    void acceptsMissingWildcardAndMatchingTags(String ifMatch) {
        assertThatCode(() -> ETags.requireMatch(ifMatch, 3)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"2\"", "3", "garbage", "W/\"3\""})
    void rejectsStaleOrMalformedTags(String ifMatch) {
        assertThatThrownBy(() -> ETags.requireMatch(ifMatch, 3))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(412));
    }

    @Test
    void quotesTheVersion() {
        assertThat(ETags.of(7)).isEqualTo("\"7\"");
    }
}

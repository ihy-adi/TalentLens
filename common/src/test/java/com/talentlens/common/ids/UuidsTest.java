package com.talentlens.common.ids;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class UuidsTest {

    @Test
    void generatesVersion7WithRfcVariant() {
        UUID id = Uuids.v7();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void embedsTimestampSoIdsSortByCreationTime() {
        UUID earlier = Uuids.v7(1_700_000_000_000L);
        UUID later = Uuids.v7(1_700_000_000_001L);

        assertThat(earlier.getMostSignificantBits() >>> 16).isEqualTo(1_700_000_000_000L);
        assertThat(earlier.toString()).isLessThan(later.toString());
    }
}

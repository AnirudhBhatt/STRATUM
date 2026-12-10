package com.stratum.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.stratum.common.id.Ids;

class IdsTest {

    @Test
    void generatesVersion7RfcVariantIds() {
        UUID id = Ids.uuidV7();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void idsAreUniqueAndOrderedByCreationMillisecond() throws InterruptedException {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(Ids.uuidV7());
            Thread.sleep(2);
        }
        assertThat(new HashSet<>(ids)).hasSize(5);
        assertThat(ids).isSortedAccordingTo((a, b) -> a.toString().compareTo(b.toString()));
    }

    @Test
    void transactionReferencesUseUnambiguousAlphabet() {
        for (int i = 0; i < 200; i++) {
            assertThat(Ids.transactionReference()).matches("STR-[0-9A-HJKMNP-TV-Z]{8}");
        }
    }
}

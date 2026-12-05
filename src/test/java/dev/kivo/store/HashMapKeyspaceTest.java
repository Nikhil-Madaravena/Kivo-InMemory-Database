package dev.kivo.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HashMapKeyspaceTest {

    private final ManualClock clock = new ManualClock(1_000_000);
    private final HashMapKeyspace ks = new HashMapKeyspace(clock);

    private static byte[] b(String s) {
        return s.getBytes();
    }

    @Test void missingKey() {
        assertThat(ks.get("nope")).isNull();
        assertThat(ks.exists("nope")).isFalse();
        assertThat(ks.delete("nope")).isFalse();
        assertThat(ks.expiresAt("nope")).isEqualTo(Keyspace.MISSING);
        assertThat(ks.setExpiresAt("nope", 5)).isFalse();
        assertThat(ks.size()).isZero();
    }

    @Test void setGetOverwriteDelete() {
        ks.set("k", b("v1"), Keyspace.NO_EXPIRY);
        assertThat(ks.get("k")).isEqualTo(b("v1"));
        ks.set("k", b("v2"), Keyspace.NO_EXPIRY);
        assertThat(ks.get("k")).isEqualTo(b("v2"));
        assertThat(ks.size()).isEqualTo(1);
        assertThat(ks.exists("k")).isTrue();
        assertThat(ks.delete("k")).isTrue();
        assertThat(ks.delete("k")).isFalse();
        assertThat(ks.size()).isZero();
    }

    @Test void expiryBoundaryIsInclusive() {
        ks.set("k", b("v"), clock.nowMs() + 1000);
        clock.advance(999);
        assertThat(ks.get("k")).isEqualTo(b("v"));
        clock.advance(1); // now == expiresAt: gone
        assertThat(ks.get("k")).isNull();
    }

    @Test void expiredKeyIsRemovedOnRead() {
        ks.set("k", b("v"), clock.nowMs() + 10);
        clock.advance(10);
        assertThat(ks.size()).isEqualTo(1); // nobody looked yet
        assertThat(ks.exists("k")).isFalse();
        assertThat(ks.size()).isZero();     // the read removed it
    }

    @Test void deletingExpiredKeyReportsFalse() {
        ks.set("k", b("v"), clock.nowMs() + 10);
        clock.advance(10);
        assertThat(ks.delete("k")).isFalse();
    }

    @Test void expiresAtAndSetExpiresAt() {
        ks.set("k", b("v"), Keyspace.NO_EXPIRY);
        assertThat(ks.expiresAt("k")).isEqualTo(Keyspace.NO_EXPIRY);
        assertThat(ks.setExpiresAt("k", clock.nowMs() + 500)).isTrue();
        assertThat(ks.expiresAt("k")).isEqualTo(clock.nowMs() + 500);
        assertThat(ks.get("k")).isEqualTo(b("v"));
        assertThat(ks.setExpiresAt("k", Keyspace.NO_EXPIRY)).isTrue();
        clock.advance(10_000);
        assertThat(ks.get("k")).isEqualTo(b("v"));
    }

    @Test void plainSetClearsOldExpiry() {
        ks.set("k", b("v"), clock.nowMs() + 10);
        ks.set("k", b("w"), Keyspace.NO_EXPIRY);
        clock.advance(100);
        assertThat(ks.get("k")).isEqualTo(b("w"));
    }
}

package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TokenCodecTest {

    @Test
    void newTokensAreRandomPrefixedAndHashable() {
        String a = TokenCodec.newToken();
        String b = TokenCodec.newToken();
        assertThat(a).startsWith(TokenCodec.PREFIX).hasSize(TokenCodec.PREFIX.length() + 43).isNotEqualTo(b);
        assertThat(TokenCodec.sha256Hex(a)).hasSize(64).isNotEqualTo(TokenCodec.sha256Hex(b)).doesNotContain(a);
        assertThat(TokenCodec.hint(a)).isEqualTo(a.substring(a.length() - 4));
    }

    @Test
    void bearerHeaderIsParsedStrictly() {
        assertThat(TokenCodec.fromAuthorizationHeader("Bearer abc")).isEqualTo("abc");
        assertThat(TokenCodec.fromAuthorizationHeader("bearer   abc ")).isEqualTo("abc");
        assertThat(TokenCodec.fromAuthorizationHeader(null)).isNull();
        assertThat(TokenCodec.fromAuthorizationHeader("Basic abc")).isNull();
        assertThat(TokenCodec.fromAuthorizationHeader("Bearer ")).isNull();
        assertThat(TokenCodec.fromAuthorizationHeader("Bearer a b")).isNull();
        assertThat(TokenCodec.fromAuthorizationHeader("Bearer " + "x".repeat(300))).isNull();
    }
}

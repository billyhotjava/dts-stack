package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CidrTest {

    @Test
    void singleIpBecomesHostRoute() {
        Cidr cidr = Cidr.parse(" 10.1.2.3 ");
        assertThat(cidr.canonical()).isEqualTo("10.1.2.3/32");
        assertThat(cidr.matches("10.1.2.3")).isTrue();
        assertThat(cidr.matches("10.1.2.4")).isFalse();
    }

    @Test
    void networkIsMaskedAndMatched() {
        Cidr cidr = Cidr.parse("192.168.10.77/24");
        assertThat(cidr.canonical()).isEqualTo("192.168.10.0/24");
        assertThat(cidr.matches("192.168.10.1")).isTrue();
        assertThat(cidr.matches("192.168.11.1")).isFalse();
        assertThat(cidr.matches("::ffff:192.168.10.5")).isTrue();
    }

    @Test
    void ipv6IsSupported() {
        Cidr cidr = Cidr.parse("fd00:1::/64");
        assertThat(cidr.matches("fd00:1::1234")).isTrue();
        assertThat(cidr.matches("fd00:2::1")).isFalse();
        assertThat(cidr.matches("10.0.0.1")).isFalse();
    }

    @Test
    void wholeInternetAndGarbageAreRejected() {
        assertThatThrownBy(() -> Cidr.parse("0.0.0.0/0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Cidr.parse("::/0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Cidr.parse("10.0.0.1/33")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Cidr.parse("300.1.1.1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Cidr.parse("example.com")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Cidr.parse("10.0.0.1/abc")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unparsableClientIpNeverMatches() {
        Cidr cidr = Cidr.parse("10.0.0.0/8");
        assertThat(cidr.matches(null)).isFalse();
        assertThat(cidr.matches("unknown")).isFalse();
        assertThat(cidr.matches("localhost")).isFalse();
    }
}

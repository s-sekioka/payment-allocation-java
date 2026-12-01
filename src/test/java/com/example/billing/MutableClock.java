package com.example.billing;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * テストで「今」を決める時計。本体の {@code Clock} の Bean の代わりに使い、テストの中で進められる。
 * 時間帯はわざと UTC にしておく。本体が時計の時間帯に頼らず日本の日付にしていること（{@code BusinessDate#of}）も、これで確かめられる。
 */
public final class MutableClock extends Clock {

	private volatile Instant instant;

	MutableClock(Instant instant) {
		this.instant = instant;
	}

	public void set(Instant instant) {
		this.instant = instant;
	}

	@Override
	public Instant instant() {
		return instant;
	}

	@Override
	public ZoneId getZone() {
		return ZoneOffset.UTC;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		throw new UnsupportedOperationException("テストの時計は時間帯を変えない");
	}

	/** {@code @Import} すると、本体の時計より先にこの時計が使われる。 */
	@TestConfiguration(proxyBeanMethods = false)
	public static class Config {

		@Bean
		@Primary
		MutableClock mutableClock() {
			return new MutableClock(Instant.parse("2026-11-02T03:00:00Z"));
		}

	}

}

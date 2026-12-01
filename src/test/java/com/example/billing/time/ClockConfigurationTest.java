package com.example.billing.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * 本番の時計の Bean を、Spring を起動せずに確かめる。テストの多くは {@code MutableClock} に差し替えるので、これが無いと本番の Bean が
 * 壊れても（時計が無い・時間帯が違う）気づけない。
 */
class ClockConfigurationTest {

	@Test
	void 時計の時間帯は業務の日付の時間帯である() {
		Clock clock = new ClockConfiguration().clock();

		assertThat(clock.getZone()).isEqualTo(BusinessDate.ZONE);
	}

	@Test
	void 時計は今の時刻を返す() {
		Clock clock = new ClockConfiguration().clock();
		Instant before = Instant.now();

		Instant now = clock.instant();

		assertThat(now).isBetween(before, Instant.now());
	}

}

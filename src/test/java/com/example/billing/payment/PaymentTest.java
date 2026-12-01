package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;

import com.example.billing.money.Yen;
import org.junit.jupiter.api.Test;

/** 入金の振込日の決まり。日本の日付で数え、日本の 0:00 は UTC の前日 15:00。 */
class PaymentTest {

	/** 日本の 2026-11-02 の 12:00。 */
	private static final Instant NOV_2_NOON_JST = Instant.parse("2026-11-02T03:00:00Z");

	/** 日本の 2026-11-02 の 0:00 ちょうど（UTC では前日の 15:00）。 */
	private static final Instant NOV_2_START_JST = Instant.parse("2026-11-01T15:00:00Z");

	/** 日本の 2026-11-01 の 23:59:59.999999（DB の時刻の細かさ）。 */
	private static final Instant NOV_1_END_JST = Instant.parse("2026-11-01T14:59:59.999999Z");

	@Test
	void 手で記録する入金は振込日が今日なら作れる() {
		Payment payment = Payment.manual(new Yen(1_000), LocalDate.of(2026, 11, 2), NOV_2_NOON_JST);

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(2026, 11, 2));
		assertThat(payment.getReceivedAt()).isEqualTo(NOV_2_NOON_JST);
		assertThat(payment.getSource()).isEqualTo(PaymentSource.MANUAL);
	}

	@Test
	void 手で記録する入金は振込日が明日なら作れない() {
		assertThatThrownBy(() -> Payment.manual(new Yen(1_000), LocalDate.of(2026, 11, 3), NOV_2_NOON_JST))
			.isInstanceOfSatisfying(FuturePaidOnException.class, e -> {
				assertThat(e.paidOn()).isEqualTo(LocalDate.of(2026, 11, 3));
				assertThat(e.receivedOn()).isEqualTo(LocalDate.of(2026, 11, 2));
			});
	}

	@Test
	void 手で記録する入金は請求を作る前の日付の振込日でも作れる() {
		// 前払い。明細にあれば本当のことなので受ける
		Payment payment = Payment.manual(new Yen(1_000), LocalDate.of(2025, 1, 15), NOV_2_NOON_JST);

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(2025, 1, 15));
	}

	@Test
	void 手で記録する入金は振込日が1000年1月1日なら作れる() {
		// 下限は MySQL の DATE が保証する範囲から来る技術の下限で、業務の下限ではない（前払いはここまで受ける）
		Payment payment = Payment.manual(new Yen(1_000), LocalDate.of(1000, 1, 1), NOV_2_NOON_JST);

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(1000, 1, 1));
	}

	@Test
	void 手で記録する入金は振込日が1000年1月1日より前なら作れない() {
		assertThatThrownBy(() -> Payment.manual(new Yen(1_000), LocalDate.of(999, 12, 31), NOV_2_NOON_JST))
			.isInstanceOfSatisfying(PaidOnBeforeMinimumException.class, e -> {
				assertThat(e.paidOn()).isEqualTo(LocalDate.of(999, 12, 31));
				assertThat(e.minimum()).isEqualTo(LocalDate.of(1000, 1, 1));
			});
		assertThatThrownBy(() -> Payment.manual(new Yen(1_000), LocalDate.of(0, 1, 1), NOV_2_NOON_JST))
			.isInstanceOf(PaidOnBeforeMinimumException.class);
	}

	@Test
	void 日本の0時を過ぎていれば受け付けた日は日本の日付で今日になりその日の振込日を受ける() {
		// UTC ではまだ 11-01 だが、日本では 11-02 になっている
		Payment payment = Payment.manual(new Yen(1_000), LocalDate.of(2026, 11, 2), NOV_2_START_JST);

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(2026, 11, 2));
	}

	@Test
	void 日本の0時の前なら受け付けた日はまだ前の日なので翌日の振込日は受けない() {
		assertThatThrownBy(() -> Payment.manual(new Yen(1_000), LocalDate.of(2026, 11, 2), NOV_1_END_JST))
			.isInstanceOfSatisfying(FuturePaidOnException.class,
					e -> assertThat(e.receivedOn()).isEqualTo(LocalDate.of(2026, 11, 1)));
		assertThat(Payment.manual(new Yen(1_000), LocalDate.of(2026, 11, 1), NOV_1_END_JST).getPaidOn())
			.isEqualTo(LocalDate.of(2026, 11, 1));
	}

	@Test
	void 手で記録する入金は振込日が無ければ作れない() {
		assertThatThrownBy(() -> Payment.manual(new Yen(1_000), null, NOV_2_NOON_JST)).isInstanceOf(NullPointerException.class);
	}

	@Test
	void 通知から作る入金の振込日は通知を受けた日で入金にした日ではない() {
		// 11-01 の日本の夜に受けた通知を、担当者が 11-05 に認めた
		PaymentNotification notification = new PaymentNotification("example-pay", "evt_1", 1, new Yen(1_000), NOV_1_END_JST);
		notification.process(1);

		Payment payment = Payment.fromNotification(notification, Instant.parse("2026-11-05T01:00:00Z"));

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(2026, 11, 1));
		assertThat(payment.getReceivedAt()).isEqualTo(Instant.parse("2026-11-05T01:00:00Z"));
	}

	@Test
	void 通知を受けた時刻が日本の0時ちょうどならその日が振込日() {
		PaymentNotification notification = new PaymentNotification("example-pay", "evt_1", 1, new Yen(1_000), NOV_2_START_JST);
		notification.process(1);

		Payment payment = Payment.fromNotification(notification, NOV_2_START_JST);

		assertThat(payment.getPaidOn()).isEqualTo(LocalDate.of(2026, 11, 2));
	}

}

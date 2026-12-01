package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import com.example.billing.money.Yen;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentNotificationTest {

	private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");

	@Test
	void 英数字と記号の一部は通知のIDに使える() {
		PaymentNotification notification = new PaymentNotification("example-pay", "evt_1.A:b-2", 1, new Yen(100), NOW);

		assertThat(notification.getNotificationId()).isEqualTo("evt_1.A:b-2");
		assertThat(notification.getStatus()).isEqualTo(NotificationStatus.PENDING);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "evt\r\nFAKE", "evt 1", "evt１", "évt", "evt/1" })
	void 使えない文字の通知のIDでは作れない(String notificationId) {
		assertThatThrownBy(() -> new PaymentNotification("example-pay", notificationId, 1, new Yen(100), NOW))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 使えない文字の決済サービスの名前では作れない() {
		assertThatThrownBy(() -> new PaymentNotification("example pay", "evt_1", 1, new Yen(100), NOW))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 確認待ちからだけ入金にしたり退けたりできる() {
		PaymentNotification processed = new PaymentNotification("example-pay", "evt_1", 1, new Yen(100), NOW);
		processed.process(2);
		PaymentNotification rejected = new PaymentNotification("example-pay", "evt_2", 1, new Yen(100), NOW);
		rejected.reject();

		assertThat(processed.getAppliedInvoiceId()).isEqualTo(2);
		assertThatThrownBy(() -> processed.reject()).isInstanceOf(NotificationStateException.class);
		assertThatThrownBy(() -> processed.process(3)).isInstanceOf(NotificationStateException.class);
		assertThatThrownBy(() -> rejected.process(2)).isInstanceOf(NotificationStateException.class);
	}

	@Test
	void 入金にした通知からだけ入金を作れる() {
		PaymentNotification pending = new PaymentNotification("example-pay", "evt_1", 1, new Yen(100), NOW);
		PaymentNotification rejected = new PaymentNotification("example-pay", "evt_2", 1, new Yen(100), NOW);
		rejected.reject();
		PaymentNotification processed = new PaymentNotification("example-pay", "evt_3", 1, new Yen(100), NOW);
		processed.process(1L);

		assertThatThrownBy(() -> Payment.fromNotification(pending, NOW)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> Payment.fromNotification(rejected, NOW)).isInstanceOf(IllegalStateException.class);
		Payment payment = Payment.fromNotification(processed, NOW);
		assertThat(payment.getAmount()).isEqualTo(new Yen(100));
		assertThat(payment.getUnallocatedAmount()).isEqualTo(new Yen(100));
	}

}

package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentNotificationService.Receipt;
import org.junit.jupiter.api.Test;

/** 応答の型の決まり。入金にした通知だけが 3 つを持ち合計が合う。それ以外は 3 つとも null。 */
class ReceiptTest {

	private static Receipt receipt(NotificationStatus status, Long paymentId, Yen allocated, Yen unallocated) {
		return new Receipt(1, status, paymentId, 2, new Yen(12_000), allocated, unallocated, false);
	}

	@Test
	void 入金にした通知は3つがあり合計が合えば作れる() {
		Receipt receipt = receipt(NotificationStatus.PROCESSED, 5L, new Yen(10_000), new Yen(2_000));

		assertThat(receipt.paymentId()).isEqualTo(5L);
		assertThat(receipt.allocatedAmount()).isEqualTo(new Yen(10_000));
		assertThat(receipt.unallocatedAmount()).isEqualTo(new Yen(2_000));
	}

	@Test
	void 入金にした通知で入金のIDが無ければ作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PROCESSED, null, new Yen(10_000), new Yen(2_000)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 入金にした通知で当てた額が無ければ作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PROCESSED, 5L, null, new Yen(2_000)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 入金にした通知でまだ当てていない額が無ければ作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PROCESSED, 5L, new Yen(10_000), null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 入金にした通知で合計が届いた額より多ければ作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PROCESSED, 5L, new Yen(10_000), new Yen(3_000)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 入金にした通知で合計が届いた額より少なければ作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PROCESSED, 5L, new Yen(10_000), new Yen(1_000)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 確認待ちと退けた通知は3つとも無ければ作れる() {
		assertThatCode(() -> receipt(NotificationStatus.PENDING, null, null, null)).doesNotThrowAnyException();
		assertThatCode(() -> receipt(NotificationStatus.REJECTED, null, null, null)).doesNotThrowAnyException();
	}

	@Test
	void 確認待ちで入金のIDがあれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PENDING, 5L, null, null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 確認待ちで当てた額があれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PENDING, null, new Yen(0), null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 確認待ちでまだ当てていない額があれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.PENDING, null, null, new Yen(0)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 退けた通知で入金のIDがあれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.REJECTED, 5L, null, null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 退けた通知で当てた額があれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.REJECTED, null, new Yen(0), null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 退けた通知でまだ当てていない額があれば作れない() {
		assertThatThrownBy(() -> receipt(NotificationStatus.REJECTED, null, null, new Yen(0)))
			.isInstanceOf(IllegalArgumentException.class);
	}

}

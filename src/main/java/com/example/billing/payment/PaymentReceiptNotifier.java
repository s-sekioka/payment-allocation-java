package com.example.billing.payment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 入金のお知らせ（メールの代わりにログに出す）。
 * 入金を記録したトランザクションがコミットした後にだけ出す（{@link TransactionalEventListener} の既定は AFTER_COMMIT）。
 * 戻したのにお知らせだけが出る、ということを防ぐ。コミットの後でアプリが落ちると、お知らせは出ないまま消える。
 */
@Component
public class PaymentReceiptNotifier {

	private static final Logger log = LoggerFactory.getLogger(PaymentReceiptNotifier.class);

	@TransactionalEventListener
	public void send(PaymentReceived event) {
		log.info("入金のお知らせ: paymentId={} invoiceId={} amount={} allocated={}", event.paymentId(),
				event.invoiceId(), event.amount(), event.allocatedAmount());
	}

}

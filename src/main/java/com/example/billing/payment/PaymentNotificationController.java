package com.example.billing.payment;

import java.time.Instant;

import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentNotificationService.Receipt;
import com.example.billing.web.PageQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 決済サービスからの入金の通知の受け口と、確認待ちの通知を担当者が扱う API。
 * 通知が本当にその決済サービスから来たか（署名）は確かめない（範囲外）。認証も無い（計画で後回し）。
 */
@RestController
class PaymentNotificationController {

	private final PaymentNotificationService notificationService;

	PaymentNotificationController(PaymentNotificationService notificationService) {
		this.notificationService = notificationService;
	}

	/** 初めての通知は 201（入金にした）か 202（確認待ち）。同じ通知の2回目は、確認待ちなら 202、それ以外は 200。 */
	@PostMapping("/payment-notifications")
	ResponseEntity<Receipt> receive(@Valid @RequestBody PaymentNotificationRequest request) {
		Receipt receipt = notificationService.receive(request.provider(), request.notificationId(),
				request.invoiceId(), new Yen(request.amount()));
		return ResponseEntity.status(statusOf(receipt)).body(receipt);
	}

	/** ページの指定と応答の形は、請求の検索（{@code GET /invoices}）と同じ。 */
	@GetMapping(path = "/payment-notifications", params = "status=PENDING")
	PagedModel<NotificationResponse> pending(@Valid @ModelAttribute PageQuery page) {
		return new PagedModel<>(notificationService.pending(page.page(), page.size()).map(NotificationResponse::of));
	}

	/** 入金にしたら 201。同じ請求で前に認めていたら 200。 */
	@PostMapping("/payment-notifications/{id}/accept")
	ResponseEntity<Receipt> accept(@PathVariable long id, @Valid @RequestBody AcceptRequest request) {
		Receipt receipt = notificationService.accept(id, request.invoiceId());
		return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.CREATED).body(receipt);
	}

	@PostMapping("/payment-notifications/{id}/reject")
	Receipt reject(@PathVariable long id) {
		return notificationService.reject(id);
	}

	private static HttpStatus statusOf(Receipt receipt) {
		if (receipt.status() == NotificationStatus.PENDING) {
			return HttpStatus.ACCEPTED;
		}
		return receipt.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
	}

	record PaymentNotificationRequest(
			@NotBlank @Size(max = 50) @Pattern(regexp = PaymentNotification.ALLOWED_ID) String provider,
			@NotBlank @Size(max = 100) @Pattern(regexp = PaymentNotification.ALLOWED_ID) String notificationId,
			@NotNull @Positive Long invoiceId, @NotNull @Positive Long amount) {
	}

	record AcceptRequest(@NotNull @Positive Long invoiceId) {
	}

	record NotificationResponse(long id, String provider, String notificationId, long invoiceId, Yen amount,
			NotificationStatus status, Instant receivedAt) {

		static NotificationResponse of(PaymentNotification notification) {
			return new NotificationResponse(notification.getId(), notification.getProvider(),
					notification.getNotificationId(), notification.getInvoiceId(), notification.getAmount(),
					notification.getStatus(), notification.getReceivedAt());
		}

	}

}

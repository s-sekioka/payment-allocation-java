package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import com.example.billing.audit.AuditRecorder;
import com.example.billing.invoice.InvoiceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 確認待ちの一覧が「読むだけ」のトランザクションで読むことを、Spring を起動せずに確かめる。読むだけにする設定は、
 * サービスを作るとき（コンストラクタ）に 1 度だけ入るので、Spring のテストが使い回す起動済みのコンテキストでは、
 * その設定を外した変異が反映されない。ここでサービスを直接作って確かめる（Spring のテストは {@code ReadOnlyTransactionTest}）。
 */
class PaymentNotificationReadOnlyTest {

	@Test
	void 確認待ちの一覧は読むだけのトランザクションで読む() {
		RecordingTransactionManager manager = new RecordingTransactionManager();
		PaymentNotificationRepository notifications = mock(PaymentNotificationRepository.class);
		Page<PaymentNotification> page = new PageImpl<>(List.of());
		when(notifications.findByStatusOrderById(eq(NotificationStatus.PENDING), any(Pageable.class)))
			.thenReturn(page);
		PaymentNotificationService service = new PaymentNotificationService(notifications,
				mock(InvoiceRepository.class), mock(PaymentRepository.class), mock(AllocationRepository.class),
				mock(AuditRecorder.class), mock(ApplicationEventPublisher.class), new TransactionTemplate(manager),
				Clock.systemUTC());

		Page<PaymentNotification> result = service.pending(0, 20);

		assertThat(result).isSameAs(page);
		assertThat(manager.readOnlyFlags).containsExactly(true);
	}

	/** 開いたトランザクションが「読むだけ」だったかを、開いた順に残すだけの、トランザクションマネージャ。 */
	private static class RecordingTransactionManager implements PlatformTransactionManager {

		final List<Boolean> readOnlyFlags = new ArrayList<>();

		@Override
		public TransactionStatus getTransaction(TransactionDefinition definition) {
			readOnlyFlags.add(definition.isReadOnly());
			return new SimpleTransactionStatus();
		}

		@Override
		public void commit(TransactionStatus status) {
		}

		@Override
		public void rollback(TransactionStatus status) {
		}

	}

}

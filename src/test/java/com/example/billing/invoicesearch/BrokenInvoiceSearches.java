package com.example.billing.invoicesearch;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.payment.Allocation;
import jakarta.persistence.EntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link InvoiceSearchService} を、わざと N+1 になる書き方にした版。テストでだけ使う。
 * 条件・並び・応答への詰め替え（{@link InvoiceSummary#of}）は本物と同じで、関連の読み方だけが違う。
 */
@TestConfiguration(proxyBeanMethods = false)
class BrokenInvoiceSearches {

	@Bean
	PerInvoiceFetch perInvoiceFetch(InvoiceRepository invoices, EntityManager em) {
		return new PerInvoiceFetch(invoices, em);
	}

	/**
	 * 請求だけを読み、取引先・消し込み・入金は、請求ごと・消し込みごとに読みに行く（素直に書くとこうなる）。
	 * 1ページの SQL は「請求の1ページ + 全件数 + 請求ごとに（取引先 + 消し込み） + 消し込みごとに入金」に増える。
	 */
	static class PerInvoiceFetch {

		private final InvoiceRepository invoices;

		private final EntityManager em;

		PerInvoiceFetch(InvoiceRepository invoices, EntityManager em) {
			this.invoices = invoices;
			this.em = em;
		}

		@Transactional(readOnly = true)
		public Page<InvoiceSummary> search(InvoiceSearchCondition condition, int page, int size) {
			// findAll(spec, pageable) には EntityGraph を付けてあるので、付かない読み方（fluent の findBy）で読む
			Page<Invoice> found = invoices.findBy(condition.toSpecification(),
					query -> query.page(PageRequest.of(page, size, InvoiceSearchService.ORDER)));
			// 取引先の名前と入金の項目は、InvoiceSummary.of が触ったときに1件ずつ読まれる
			return found.map(invoice -> InvoiceSummary.of(invoice, em
				.createQuery("select a from Allocation a where a.invoice = :invoice order by a.id", Allocation.class)
				.setParameter("invoice", invoice)
				.getResultList()));
		}

	}

}

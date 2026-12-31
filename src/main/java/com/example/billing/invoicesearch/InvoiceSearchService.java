package com.example.billing.invoicesearch;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.payment.Allocation;
import com.example.billing.payment.AllocationRepository;
import com.example.billing.time.BusinessDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 請求を読み（詳細・検索・延滞の一覧）、入金の内訳と一緒に返す。
 * <p>
 * 1ページを読む SQL の数は、ページの件数によらず決まっている（ID を先に選ぶ検索は、1ページ分の請求の ID、全件数、請求、消し込みの4本。
 * 先に選ばない検索は、請求の1ページ、全件数、消し込みの3本。どちらで読むかは {@link #pageOf}）。
 * ページが埋まらなければ Spring Data が全件数の SQL を省くので1本減り、請求が無ければ請求の本体と消し込みを読まない。
 * <ul>
 * <li>取引先は、請求と一緒に結合して読む（{@link InvoiceRepository#findWithCustomerByIdIn} と {@link InvoiceRepository#findAll} の EntityGraph）
 * <li>消し込みと入金は、1ページ分の請求の ID を IN で渡して、別の 1 本で読む（{@link AllocationRepository#findWithPaymentByInvoiceIdIn}）。
 * 消し込みは請求1件に複数あるので、請求と結合すると行が増える。請求に消し込みのコレクションを持たせると、{@code invoice} と {@code payment} が互いに依存する
 * </ul>
 * 遅延読み込みの関連を触るのはこのトランザクションの中だけで、外へは {@link InvoiceSummary} にして渡す。
 */
@Service
class InvoiceSearchService {

	/** 期日の古い順、同じ期日なら ID の順（ページをまたいでも並びが揺れないように、一意な ID で決着させる）。 */
	static final Sort ORDER = Sort.by("dueDate", "id");

	private final InvoiceRepository invoices;

	private final AllocationRepository allocations;

	private final Clock clock;

	InvoiceSearchService(InvoiceRepository invoices, AllocationRepository allocations, Clock clock) {
		this.invoices = invoices;
		this.allocations = allocations;
		this.clock = clock;
	}

	/** 請求の詳細。形は検索の1件と同じ。 */
	@Transactional(readOnly = true)
	public InvoiceSummary detail(long invoiceId) {
		Invoice invoice = invoices.findWithCustomerById(invoiceId)
			.orElseThrow(() -> new InvoiceNotFoundException(invoiceId));
		return summaryOf(invoice, allocationsOf(List.of(invoice)));
	}

	@Transactional(readOnly = true)
	public Page<InvoiceSummary> search(CustomerCondition customer, InvoiceSearchCondition condition, int page,
			int size) {
		Page<Invoice> found = pageOf(customer.toSpecification().and(condition.toSpecification()),
				condition.fitsOneIndex(customer), page, size);
		Map<Long, List<Allocation>> allocationsByInvoice = allocationsOf(found.getContent());
		return found.map(invoice -> summaryOf(invoice, allocationsByInvoice));
	}

	/**
	 * 今日（日本の日付）の時点で延滞の請求。並びは検索と同じ（期日の古い順 = 過ぎた日数の多い順、同じなら ID の順）。
	 * 読み方も検索と同じ（{@link #pageOf}）。取引先で絞る決まりは検索と同じ（{@link CustomerCondition}）。
	 */
	@Transactional(readOnly = true)
	public Page<OverdueInvoice> overdue(CustomerCondition customer, int page, int size) {
		OverdueCondition condition = new OverdueCondition(BusinessDate.of(clock.instant()));
		Page<Invoice> found = pageOf(customer.toSpecification().and(condition.toSpecification()),
				condition.fitsOneIndex(customer), page, size);
		Map<Long, List<Allocation>> allocationsByInvoice = allocationsOf(found.getContent());
		return found.map(invoice -> new OverdueInvoice(summaryOf(invoice, allocationsByInvoice),
				condition.daysOverdue(invoice)));
	}

	/**
	 * 条件に当たる請求の1ページを、取引先と一緒に読む。
	 * <ul>
	 * <li>条件と並びの列が1つの索引にそろう検索（{@code fitsOneIndex}）: 先に1ページ分の ID だけを選び、選んだ請求だけを読む。
	 * 1本で読むと、MySQL は読み飛ばす行（前のページまでの全部）でも請求の本体を引き、後ろのページほど遅くなる。ID だけなら、読み飛ばしが索引の中で済む
	 * <li>そろわない検索: 1本で読む。ID だけを選ぶと、期日の索引を頭から全部たどるような、かえって遅くなる計画を MySQL に選ばれるので
	 * </ul>
	 * ID を選んだ後に別の接続が請求を変えても、応答は ID を選んだ時点のまま（呼び出し元の1つのトランザクションで読むので。MySQL の既定の分離レベル REPEATABLE READ）。
	 */
	private Page<Invoice> pageOf(Specification<Invoice> condition, boolean fitsOneIndex, int page, int size) {
		PageRequest request = PageRequest.of(page, size, ORDER);
		if (!fitsOneIndex) {
			return invoices.findAll(condition, request);
		}
		Page<InvoiceId> ids = invoices.findBy(condition, query -> query.as(InvoiceId.class).page(request));
		if (ids.isEmpty()) {
			return new PageImpl<>(List.of(), request, ids.getTotalElements());
		}
		List<Invoice> found = invoices.findWithCustomerByIdIn(ids.map(InvoiceId::getId).getContent(), ORDER);
		return new PageImpl<>(found, request, ids.getTotalElements());
	}

	/** 請求の ID だけを選ぶ（ほかの列を選ぶと、索引の中だけで済まなくなる）。 */
	interface InvoiceId {

		Long getId();

	}

	private static InvoiceSummary summaryOf(Invoice invoice, Map<Long, List<Allocation>> allocationsByInvoice) {
		return InvoiceSummary.of(invoice, allocationsByInvoice.getOrDefault(invoice.getId(), List.of()));
	}

	private Map<Long, List<Allocation>> allocationsOf(List<Invoice> page) {
		if (page.isEmpty()) {
			return Map.of();
		}
		List<Long> invoiceIds = page.stream().map(Invoice::getId).toList();
		// 消し込みが指す請求の ID だけなら、DB に読みに行かない
		return allocations.findWithPaymentByInvoiceIdIn(invoiceIds)
			.stream()
			.collect(Collectors.groupingBy(allocation -> allocation.getInvoice().getId()));
	}

}

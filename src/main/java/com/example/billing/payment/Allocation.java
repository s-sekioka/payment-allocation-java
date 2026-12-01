package com.example.billing.payment;

import com.example.billing.invoice.Invoice;
import com.example.billing.money.Yen;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;

/** 消し込み: どの入金を、どの請求に、いくら当てたか。 */
@Entity
public class Allocation {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "payment_id")
	private Payment payment;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "invoice_id")
	private Invoice invoice;

	@Column(nullable = false)
	private Yen amount;

	protected Allocation() {
	}

	private Allocation(Payment payment, Invoice invoice, Yen amount) {
		this.payment = payment;
		this.invoice = invoice;
		this.amount = amount;
	}

	/**
	 * 入金を請求に当てる。請求残高と、入金のまだ当てていない額の両方を同じ額だけ減らす。
	 * 消し込みはここからしか作れないので、2つの額と消し込みの額が食い違わない。
	 * 請求は、呼ぶ側がロックしてから読むこと（{@link Invoice#applyPayment}）。
	 */
	public static Allocation apply(Payment payment, Invoice invoice, Yen amount) {
		// どちらが拒んでも両方とも変えないように、入金を先に確かめてから請求を変える（請求は自分で確かめてから変える）
		payment.checkAllocatable(amount);
		invoice.applyPayment(amount);
		payment.allocate(amount);
		return new Allocation(payment, invoice, amount);
	}

	public Payment getPayment() {
		return payment;
	}

	public Invoice getInvoice() {
		return invoice;
	}

	public Yen getAmount() {
		return amount;
	}

}

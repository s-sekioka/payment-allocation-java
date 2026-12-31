package com.example.billing.invoice;

import java.time.LocalDate;
import java.util.Objects;

import com.example.billing.customer.Customer;
import com.example.billing.money.Yen;
import com.example.billing.time.BusinessDate;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;

/**
 * 請求。取引先・金額・期日・請求残高と状態を持つ。
 * 金額と期日の決まりと、残高を減らす決まりは、このクラスの中で確かめる。
 */
@Entity
public class Invoice {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "customer_id")
	private Customer customer;

	/** 請求の金額。正の数（作るときに確かめる）。 */
	@Column(nullable = false)
	private Yen amount;

	/** 請求残高: この請求のうち、まだ払われていない額（こちらの帳簿の値で、口座の残高ではない）。 */
	@Column(nullable = false)
	private Yen balance;

	/**
	 * 残高があるか。MySQL が残高から計算する列（V6）で、延滞の一覧と、残高のある請求の検索の条件にだけ使う（索引 {@code ix_invoice_has_balance_due}）。
	 * 残高を変えてもこの欄は変わらないので、Java からは読まない（getter を作らない）。残高を見るときは {@link #getBalance()} を使う。
	 */
	@Column(nullable = false, insertable = false, updatable = false)
	private boolean hasBalance;

	@Column(nullable = false)
	private LocalDate dueDate;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private InvoiceStatus status;

	protected Invoice() {
	}

	/**
	 * 期日が過去の請求も作れる（過去の請求を後から入れる業務があるため）。
	 * ただし {@link BusinessDate#MIN_DATE}〜{@link BusinessDate#MAX_DATE} の外は受けない（技術の範囲）。
	 */
	public Invoice(Customer customer, Yen amount, LocalDate dueDate) {
		if (!amount.isPositive()) {
			throw new IllegalArgumentException("請求の金額は正の数にします: " + amount);
		}
		checkDueDate(dueDate);
		this.customer = customer;
		this.amount = amount;
		this.balance = amount;
		this.dueDate = dueDate;
		this.status = InvoiceStatus.UNPAID;
	}

	/**
	 * 期日の確かめ。null・{@link BusinessDate#MIN_DATE} より前・{@link BusinessDate#MAX_DATE} より後は受けない。
	 * コンストラクタが呼ぶほか、取引先を探す前に先に確かめたい呼び出し側（{@link InvoiceService#create}）も呼ぶ（無い取引先でも範囲外の期日なら 400）。
	 */
	static void checkDueDate(LocalDate dueDate) {
		Objects.requireNonNull(dueDate, "請求の期日は必須です");
		if (dueDate.isBefore(BusinessDate.MIN_DATE)) {
			throw new DueDateBeforeMinimumException(dueDate, BusinessDate.MIN_DATE);
		}
		if (dueDate.isAfter(BusinessDate.MAX_DATE)) {
			throw new DueDateAfterMaximumException(dueDate, BusinessDate.MAX_DATE);
		}
	}

	/**
	 * 入金を当てて残高を減らす。残高を超える金額は当てない。
	 * 同時に呼ばれると残高を読んでから書くまでの間に割り込まれるので、
	 * 呼ぶ側はこの請求の行をロックしてから読むこと（{@link InvoiceRepository#findByIdForUpdate}）。
	 */
	public void applyPayment(Yen paid) {
		if (!paid.isPositive()) {
			throw new IllegalArgumentException("当てる金額は正の数にします: " + paid);
		}
		if (paid.isGreaterThan(balance)) {
			throw new OverpaymentException(id, balance, paid);
		}
		balance = balance.minus(paid);
		status = balance.isPositive() ? InvoiceStatus.PARTIALLY_PAID : InvoiceStatus.PAID;
	}

	public Long getId() {
		return id;
	}

	public Customer getCustomer() {
		return customer;
	}

	public Yen getAmount() {
		return amount;
	}

	public Yen getBalance() {
		return balance;
	}

	public LocalDate getDueDate() {
		return dueDate;
	}

	public InvoiceStatus getStatus() {
		return status;
	}

}

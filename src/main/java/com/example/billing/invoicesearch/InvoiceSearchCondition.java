package com.example.billing.invoicesearch;

import static java.lang.annotation.ElementType.FIELD;
import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.time.BusinessDate;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;

/**
 * 請求の検索の条件（取引先は {@link CustomerCondition}）。どれも省ける。指定したものは AND でかかる。
 * 状態は複数を指定でき（{@code status=UNPAID&status=PARTIALLY_PAID} または {@code status=UNPAID,PARTIALLY_PAID}）、どれかに当たれば残す。
 * 空の要素（{@code status=UNPAID,}・{@code status=,}）は無視する（値の無い {@code status=} を省いたのと同じに扱うのに揃える）。
 * 期日の範囲は両端を含む。{@code dueFrom} が {@code dueTo} より後なら、データによらず必ず空になるので、打ち間違いとみて 400 にする。
 * 期日の範囲は 1000-01-01〜9999-12-31（{@link BusinessDate}）。外なら 400。
 */
@InvoiceSearchCondition.NotAfterDueTo
record InvoiceSearchCondition(Set<InvoiceStatus> status,
		@DateTimeFormat(iso = ISO.DATE) @InvoiceSearchCondition.BusinessDateRange LocalDate dueFrom,
		@DateTimeFormat(iso = ISO.DATE) @InvoiceSearchCondition.BusinessDateRange LocalDate dueTo) {

	InvoiceSearchCondition {
		// カンマ区切りの空の要素は null に変換されて届く
		status = (status == null) ? Set.of()
				: status.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
	}

	/** 期日の範囲が逆（{@code dueFrom} が {@code dueTo} より後）でないか。片方だけなら範囲は逆にならない。 */
	boolean hasOrderedDueRange() {
		return dueFrom == null || dueTo == null || !dueFrom.isAfter(dueTo);
	}

	/** 指定した条件だけを WHERE に並べる（省いた条件は SQL に出さないので、索引の選び方を邪魔しない）。 */
	Specification<Invoice> toSpecification() {
		List<Specification<Invoice>> conditions = new ArrayList<>();
		if (searchesByHasBalance()) {
			// 残高のある請求をまとめて探すときは、延滞の一覧と同じ列で比べる。状態の IN のままだと、古い入金済みの請求を大量に読み飛ばす（V6）
			conditions.add((invoice, query, cb) -> cb.equal(invoice.get("hasBalance"), true));
		}
		else if (!status.isEmpty()) {
			conditions.add((invoice, query, cb) -> invoice.get("status").in(status));
		}
		if (dueFrom != null) {
			conditions.add((invoice, query, cb) -> cb.greaterThanOrEqualTo(invoice.<LocalDate>get("dueDate"), dueFrom));
		}
		if (dueTo != null) {
			conditions.add((invoice, query, cb) -> cb.lessThanOrEqualTo(invoice.<LocalDate>get("dueDate"), dueTo));
		}
		return Specification.allOf(conditions);
	}

	/** 残高のある状態をすべて（かつ、それだけを）指定したか。そのときは状態でなく、残高があるかの列で比べる。 */
	private boolean searchesByHasBalance() {
		return status.equals(InvoiceStatus.withBalance());
	}

	/**
	 * {@link #toSpecification()} と取引先の条件の列と、並びの列（期日・ID）が、1つの索引（V4・V6）にそろうか。期日の範囲は、どの索引でもそろう。
	 * <ul>
	 * <li>取引先で絞るとき: 状態を指定しなければそろう（{@code ix_invoice_customer_due}）。取引先と、状態か残高があるかの両方を持つ索引は無い
	 * <li>絞らないとき: 状態なし（{@code ix_invoice_due}）・状態1つ（{@code ix_invoice_status_due}）・残高あり（{@code ix_invoice_has_balance_due}）ならそろう。
	 * 入金済みを含む複数の状態は、状態の IN のままで、索引の中では状態ごとに期日が並ぶので、そろわない
	 * </ul>
	 */
	boolean fitsOneIndex(CustomerCondition customer) {
		if (customer.isSpecified()) {
			return status.isEmpty();
		}
		return status.size() <= 1 || searchesByHasBalance();
	}

	/**
	 * 期日の範囲が逆なら、入力の検証の 400 にする（項目は {@code dueFrom}、理由はこの注釈の名前 {@code NotAfterDueTo}。「dueFrom は dueTo より後でない」と読む）。
	 * 確かめる中身は {@link #hasOrderedDueRange()}。
	 */
	@Target(TYPE)
	@Retention(RUNTIME)
	@Constraint(validatedBy = NotAfterDueTo.Validator.class)
	@interface NotAfterDueTo {

		String message() default "dueFrom は dueTo より後にできません";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};

		class Validator implements ConstraintValidator<NotAfterDueTo, InvoiceSearchCondition> {

			@Override
			public boolean isValid(InvoiceSearchCondition condition, ConstraintValidatorContext context) {
				if (condition.hasOrderedDueRange()) {
					return true;
				}
				// 請求全体の誤りではなく、dueFrom の項目の誤りとして返す
				context.disableDefaultConstraintViolation();
				context.buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
					.addPropertyNode("dueFrom")
					.addConstraintViolation();
				return false;
			}

		}

	}

	/**
	 * 期日の指定が、業務の日付の範囲（{@link BusinessDate#isWithinRange}）の外なら、入力の検証の 400 にする（項目は付けた先の
	 * {@code dueFrom}・{@code dueTo}、理由はこの注釈の名前 {@code BusinessDateRange}）。省いた（null）なら通す。
	 */
	@Target(FIELD)
	@Retention(RUNTIME)
	@Constraint(validatedBy = BusinessDateRange.Validator.class)
	@interface BusinessDateRange {

		String message() default "期日は 1000-01-01 から 9999-12-31 の間にしてください";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};

		class Validator implements ConstraintValidator<BusinessDateRange, LocalDate> {

			@Override
			public boolean isValid(LocalDate date, ConstraintValidatorContext context) {
				return date == null || BusinessDate.isWithinRange(date);
			}

		}

	}

}

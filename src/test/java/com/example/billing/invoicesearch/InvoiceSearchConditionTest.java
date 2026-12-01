package com.example.billing.invoicesearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;

/**
 * 期日の範囲の検証を、Spring を起動せずに確かめる。応答の {@code errors} には項目の誤りしか入らない（請求全体の誤りは捨てられる）ので、
 * 応答だけを見るテストでは、請求全体の既定の誤りが余計に出ても気づけない。ここでは検証の結果そのものを見る。
 */
class InvoiceSearchConditionTest {

	@Test
	void 期日の始まりが終わりより後なら誤りは1件で項目はdueFromだけ() {
		InvoiceSearchCondition condition = new InvoiceSearchCondition(Set.of(), LocalDate.of(2026, 12, 1),
				LocalDate.of(2026, 11, 30));

		Set<ConstraintViolation<InvoiceSearchCondition>> violations = 検証する(condition);

		assertThat(violations).hasSize(1);
		ConstraintViolation<InvoiceSearchCondition> violation = violations.iterator().next();
		assertThat(violation.getPropertyPath().toString()).isEqualTo("dueFrom");
		assertThat(violation.getMessage()).isEqualTo("dueFrom は dueTo より後にできません");
	}

	@Test
	void 期日の始まりと終わりが同じ日なら誤りは無い() {
		InvoiceSearchCondition condition = new InvoiceSearchCondition(Set.of(), LocalDate.of(2026, 11, 30),
				LocalDate.of(2026, 11, 30));

		assertThat(検証する(condition)).isEmpty();
	}

	@Test
	void 期日が業務の日付の範囲の両端ちょうどなら誤りは無い() {
		InvoiceSearchCondition condition = new InvoiceSearchCondition(Set.of(), LocalDate.of(1000, 1, 1),
				LocalDate.of(9999, 12, 31));

		assertThat(検証する(condition)).isEmpty();
	}

	@Test
	void 期日の始まりが下限より1日前なら誤りは1件で項目はdueFromだけ() {
		InvoiceSearchCondition condition = new InvoiceSearchCondition(Set.of(), LocalDate.of(999, 12, 31), null);

		assertThat(検証する(condition)).singleElement().satisfies(violation -> {
			assertThat(violation.getPropertyPath().toString()).isEqualTo("dueFrom");
			assertThat(violation.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName())
				.isEqualTo("BusinessDateRange");
		});
	}

	@Test
	void 期日の終わりが上限より1日後なら誤りは1件で項目はdueToだけ() {
		InvoiceSearchCondition condition = new InvoiceSearchCondition(Set.of(), null, LocalDate.of(10000, 1, 1));

		assertThat(検証する(condition)).singleElement().satisfies(violation -> {
			assertThat(violation.getPropertyPath().toString()).isEqualTo("dueTo");
			assertThat(violation.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName())
				.isEqualTo("BusinessDateRange");
		});
	}

	@Test
	void 期日を省いたなら範囲の誤りは無い() {
		assertThat(検証する(new InvoiceSearchCondition(Set.of(), null, null))).isEmpty();
	}

	private static Set<ConstraintViolation<InvoiceSearchCondition>> 検証する(InvoiceSearchCondition condition) {
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			Validator validator = factory.getValidator();
			return validator.validate(condition);
		}
	}

}

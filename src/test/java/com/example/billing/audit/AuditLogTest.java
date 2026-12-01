package com.example.billing.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import com.example.billing.money.Yen;
import org.junit.jupiter.api.Test;

/** 監査の記録の金額は、新しく作る行には必ず入れる（V2 より前の行だけが null）。Spring と DB は使わない。 */
class AuditLogTest {

	private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");

	@Test
	void 金額を入れれば成功の記録を作れる() {
		AuditLog log = AuditLog.success("PAYMENT", 1L, 10L, new Yen(1_000), NOW);

		assertThat(log.getAmount()).isEqualTo(new Yen(1_000));
	}

	@Test
	void 成功の記録に金額が無いと作れない() {
		assertThatThrownBy(() -> AuditLog.success("PAYMENT", 1L, 10L, null, NOW))
			.isInstanceOf(NullPointerException.class);
	}

	@Test
	void 判断の記録に金額が無いと作れない() {
		assertThatThrownBy(() -> AuditLog.decision("PAYMENT", 1L, null, "退けた", NOW))
			.isInstanceOf(NullPointerException.class);
	}

	@Test
	void 失敗の記録に金額が無いと作れない() {
		assertThatThrownBy(() -> AuditLog.failure("PAYMENT", 1L, null, "失敗", NOW))
			.isInstanceOf(NullPointerException.class);
	}

}

package com.example.billing.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 円の金額の決まり。0 以上だけを持ち、足し引き・比べは円の整数で行う。 */
class YenTest {

	@Test
	void 金額は0円から持てる() {
		assertThat(new Yen(0).value()).isZero();
		assertThat(new Yen(3_000).value()).isEqualTo(3_000);
		assertThat(Yen.ZERO).isEqualTo(new Yen(0));
	}

	@Test
	void 負の金額は作れない() {
		assertThatThrownBy(() -> new Yen(-1)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 同じ金額は等しい() {
		assertThat(new Yen(3_000)).isEqualTo(new Yen(3_000)).isNotEqualTo(new Yen(3_001));
	}

	@Test
	void 足す() {
		assertThat(new Yen(1_000).plus(new Yen(2_000))).isEqualTo(new Yen(3_000));
	}

	@Test
	void 足してlongの上限を超えたら負に回り込まず例外() {
		assertThatThrownBy(() -> new Yen(Long.MAX_VALUE).plus(new Yen(1))).isInstanceOf(ArithmeticException.class);
	}

	@Test
	void 引く() {
		assertThat(new Yen(3_000).minus(new Yen(1_000))).isEqualTo(new Yen(2_000));
		assertThat(new Yen(3_000).minus(new Yen(3_000))).isEqualTo(Yen.ZERO);
	}

	@Test
	void 引いて負になるなら例外() {
		assertThatThrownBy(() -> new Yen(1_000).minus(new Yen(1_001))).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 正かどうか() {
		assertThat(new Yen(1).isPositive()).isTrue();
		assertThat(Yen.ZERO.isPositive()).isFalse();
	}

	@Test
	void 大きいかどうか() {
		assertThat(new Yen(1_001).isGreaterThan(new Yen(1_000))).isTrue();
		assertThat(new Yen(1_000).isGreaterThan(new Yen(1_000))).isFalse();
		assertThat(new Yen(999).isGreaterThan(new Yen(1_000))).isFalse();
	}

	@Test
	void 小さいほうを返し同じなら自分を返す() {
		Yen small = new Yen(1_000);
		Yen large = new Yen(3_000);
		Yen same = new Yen(1_000);

		assertThat(small.min(large)).isSameAs(small);
		assertThat(large.min(small)).isSameAs(small);
		assertThat(small.min(same)).isSameAs(small);
	}

	@Test
	void 文字列は数字だけで例外の文とログが素のlongのときと同じ形になる() {
		assertThat(new Yen(3_000)).hasToString("3000");
		assertThat("残高 " + new Yen(7_000) + " 円").isEqualTo("残高 7000 円");
	}

	@Test
	void JSONには数値だけを出す() {
		JsonMapper json = JsonMapper.builder().build();

		assertThat(json.writeValueAsString(new Yen(3_000))).isEqualTo("3000");
		assertThat(json.writeValueAsString(new Line(new Yen(3_000)))).isEqualTo("{\"amount\":3000}");
	}

	record Line(Yen amount) {
	}

}

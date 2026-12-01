package com.example.billing.money;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 円の金額。中身は円の整数（円は補助単位の桁数が 0 なので、小数を持たない）。
 * <p>
 * 0 以上だけを持つ（請求残高・まだ当てていない額は 0 になる。返金や貸方は扱わないので、負の金額は無い）。
 * 「正であること」（請求・入金・通知の金額、当てる額）は、それを決まりに持つエンティティが {@link #isPositive()} で確かめる。
 * <p>
 * 金額を素の {@code long} で渡すと、請求の ID などと取り違えてもコンパイルが通る。この型で受けると通らない。
 * DB の列は BIGINT の円の整数のまま（{@link YenConverter}）、API の JSON も数値のまま（{@link #value()} の {@code @JsonValue}）。
 * 外貨を扱うと決めたら、通貨を持つ型に広げる（docs/なぜ/テーマ1_入金の消し込み.md の 7 節）。
 */
public record Yen(long value) {

	public static final Yen ZERO = new Yen(0);

	public Yen {
		if (value < 0) {
			throw new IllegalArgumentException("金額は 0 円以上にします: " + value);
		}
	}

	/** 円の整数。JSON には、この数値だけを出す（{@code {"value": 3000}} でなく {@code 3000}）。 */
	@JsonValue
	@Override
	public long value() {
		return value;
	}

	/** 足す。{@code long} の上限を超えたら、黙って負に回り込ませずに {@link ArithmeticException}。 */
	public Yen plus(Yen other) {
		return new Yen(Math.addExact(value, other.value));
	}

	/** 引く。結果が負になる引き算は、0 以上の決まりで例外になる（呼ぶ側が先に比べて止めること）。 */
	public Yen minus(Yen other) {
		return new Yen(value - other.value);
	}

	public boolean isPositive() {
		return value > 0;
	}

	public boolean isGreaterThan(Yen other) {
		return value > other.value;
	}

	/** 小さいほう。同じなら自分。 */
	public Yen min(Yen other) {
		return other.value < value ? other : this;
	}

	/** 数字だけ（例: {@code 3000}）。例外の文とログは、素の {@code long} だったときと同じ形になる。 */
	@Override
	public String toString() {
		return Long.toString(value);
	}

}

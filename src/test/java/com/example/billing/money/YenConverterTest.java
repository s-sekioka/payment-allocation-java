package com.example.billing.money;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** DB の BIGINT（円の整数）との変換。監査の記録の金額は V2 より前の行が null なので、null は null のまま。 */
class YenConverterTest {

	private final YenConverter converter = new YenConverter();

	@Test
	void 金額は円の整数にして書く() {
		assertThat(converter.convertToDatabaseColumn(new Yen(3_000))).isEqualTo(3_000L);
	}

	@Test
	void 円の整数を金額にして読む() {
		assertThat(converter.convertToEntityAttribute(3_000L)).isEqualTo(new Yen(3_000));
	}

	@Test
	void nullはnullのまま変える() {
		assertThat(converter.convertToDatabaseColumn(null)).isNull();
		assertThat(converter.convertToEntityAttribute(null)).isNull();
	}

}

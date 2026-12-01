package com.example.billing.money;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * {@link Yen} を DB の BIGINT（円の整数）との間で変える。{@code autoApply} なので、エンティティの {@link Yen} の欄すべてに効く。
 * 監査の記録の金額は、列を後から足した（V2）ので、前の行は null。null は null のまま変える。
 */
@Converter(autoApply = true)
public class YenConverter implements AttributeConverter<Yen, Long> {

	@Override
	public Long convertToDatabaseColumn(Yen yen) {
		return yen == null ? null : yen.value();
	}

	@Override
	public Yen convertToEntityAttribute(Long value) {
		return value == null ? null : new Yen(value);
	}

}

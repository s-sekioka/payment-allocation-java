package com.example.billing.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CustomerTest {

	@Test
	void 名前は100文字まで作れる() {
		String name = "あ".repeat(100);

		assertThat(new Customer(name).getName()).isEqualTo(name);
	}

	@Test
	void 名前が101文字の取引先は作れない() {
		assertThatThrownBy(() -> new Customer("あ".repeat(101))).isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", "\t" })
	void 名前が空の取引先は作れない(String name) {
		assertThatThrownBy(() -> new Customer(name)).isInstanceOf(IllegalArgumentException.class);
	}

}

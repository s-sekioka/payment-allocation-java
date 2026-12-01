package com.example.billing.customer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/** 取引先。名前の決まり（空でない・100 文字まで）は、このクラスのコンストラクタで確かめる。 */
@Entity
public class Customer {

	public static final int MAX_NAME_LENGTH = 100;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 100)
	private String name;

	protected Customer() {
	}

	/** 名前の決まり（空でない・100文字まで）はここで確かめる。API の検証だけに頼ると、別の入口から作ったときに抜ける。 */
	public Customer(String name) {
		if (name == null || name.isBlank() || name.length() > MAX_NAME_LENGTH) {
			throw new IllegalArgumentException("取引先の名前は空でなく、" + MAX_NAME_LENGTH + "文字までにします");
		}
		this.name = name;
	}

	public Long getId() {
		return id;
	}

	public String getName() {
		return name;
	}

}

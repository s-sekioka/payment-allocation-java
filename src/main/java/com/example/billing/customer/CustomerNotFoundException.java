package com.example.billing.customer;

/** 取引先が無い。{@code ApiExceptionHandler} が 404 にする。 */
public class CustomerNotFoundException extends RuntimeException {

	public CustomerNotFoundException(long customerId) {
		super("取引先が見つかりません: " + customerId);
	}

}

package com.example.billing;

import org.springframework.boot.SpringApplication;

public class TestPaymentAllocationApplication {

	public static void main(String[] args) {
		SpringApplication.from(PaymentAllocationApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}

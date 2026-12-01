package com.example.billing.customer;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 取引先を作る API（{@code POST /customers}）。 */
@RestController
@RequestMapping("/customers")
class CustomerController {

	private final CustomerRepository customers;

	CustomerController(CustomerRepository customers) {
		this.customers = customers;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	CustomerResponse create(@Valid @RequestBody CreateCustomerRequest request) {
		Customer customer = customers.save(new Customer(request.name()));
		return new CustomerResponse(customer.getId(), customer.getName());
	}

	record CreateCustomerRequest(@NotBlank @Size(max = Customer.MAX_NAME_LENGTH) String name) {
	}

	record CustomerResponse(long id, String name) {
	}

}

package com.example.billing.invoice;

import java.time.LocalDate;

import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerNotFoundException;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.money.Yen;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 請求を作る（取引先を探して、請求を保存する）。期日の範囲は、取引先を探す前に確かめる。 */
@Service
public class InvoiceService {

	private final CustomerRepository customers;

	private final InvoiceRepository invoices;

	public InvoiceService(CustomerRepository customers, InvoiceRepository invoices) {
		this.customers = customers;
		this.invoices = invoices;
	}

	@Transactional
	public Invoice create(long customerId, Yen amount, LocalDate dueDate) {
		// 期日の範囲は取引先を探す前に確かめる（無い取引先でも範囲外の期日なら 404 でなく 400。振込日と同じ順）
		Invoice.checkDueDate(dueDate);
		Customer customer = customers.findById(customerId)
			.orElseThrow(() -> new CustomerNotFoundException(customerId));
		return invoices.save(new Invoice(customer, amount, dueDate));
	}

}

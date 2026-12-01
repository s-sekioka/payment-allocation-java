package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * V5 が、今ある入金の振込日を、受け付けた時刻の日本の日付で埋めてから NOT NULL にすることを確かめる。
 * V4 まで作ったデータベースに入金を入れてから、最新まで進める。アプリのデータベース（test）は使わない。
 */
class PaidOnMigrationTest {

	static JdbcTemplate jdbc;

	@BeforeAll
	static void migrate() {
		TestcontainersConfiguration.MYSQL.start();
		MySQLContainer mysql = TestcontainersConfiguration.MYSQL;
		JdbcTemplate root = new JdbcTemplate(
				new DriverManagerDataSource(mysql.getJdbcUrl(), "root", mysql.getPassword()));
		root.execute("drop database if exists migration_v5");
		root.execute("create database migration_v5");
		String url = mysql.getJdbcUrl().replaceFirst("/" + mysql.getDatabaseName() + "(?=[?]|$)", "/migration_v5");
		DataSource dataSource = new DriverManagerDataSource(url, "root", mysql.getPassword());
		Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("4").load().migrate();

		jdbc = new JdbcTemplate(dataSource);
		// 時刻は UTC で入っている（アプリは hibernate.jdbc.time_zone=UTC で書く）
		jdbc.update("insert into customer (id, name) values (1, '株式会社テスト')");
		jdbc.update("insert into invoice (id, customer_id, amount, balance, due_date, status) "
				+ "values (1, 1, 100000, 100000, '2026-11-30', 'UNPAID')");
		// 手で記録した入金。日本の 0:00 は UTC の前日 15:00
		jdbc.update("insert into payment (id, amount, unallocated_amount, received_at, source) values "
				+ "(1, 1000, 1000, '2026-11-01 14:59:59.999999', 'MANUAL'), "
				+ "(2, 1000, 1000, '2026-11-01 15:00:00.000000', 'MANUAL')");
		// 通知から作った入金。日本の 11-02 0:30 に受けた通知を、11-04 に担当者が認めた
		jdbc.update("insert into payment_notification "
				+ "(id, provider, notification_id, invoice_id, amount, status, applied_invoice_id, received_at) "
				+ "values (1, 'example-pay', 'evt_1', 999999, 1000, 'PROCESSED', 1, '2026-11-01 15:30:00')");
		jdbc.update("insert into payment (id, amount, unallocated_amount, received_at, source, notification_id) "
				+ "values (3, 1000, 1000, '2026-11-04 03:00:00', 'NOTIFICATION', 1)");

		Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
	}

	@Test
	void 手で記録した入金は受け付けた時刻の日本の日付で埋める() {
		assertThat(paidOn(1)).isEqualTo(LocalDate.of(2026, 11, 1));
		assertThat(paidOn(2)).isEqualTo(LocalDate.of(2026, 11, 2));
	}

	@Test
	void 通知から作った入金は認めた時刻ではなく通知を受けた時刻の日本の日付で埋める() {
		assertThat(paidOn(3)).isEqualTo(LocalDate.of(2026, 11, 2));
	}

	@Test
	void 埋めた後は振込日の列をNOTNULLにする() {
		assertThat(jdbc.queryForObject("select is_nullable from information_schema.columns "
				+ "where table_schema = 'migration_v5' and table_name = 'payment' and column_name = 'paid_on'",
				String.class)).isEqualTo("NO");
	}

	private static LocalDate paidOn(long paymentId) {
		return jdbc.queryForObject("select paid_on from payment where id = ?", LocalDate.class, paymentId);
	}

}

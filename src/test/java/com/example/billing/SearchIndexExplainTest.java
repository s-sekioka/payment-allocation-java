package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 一覧の SQL に V4 の索引が使われることを、MySQL 8.4 の EXPLAIN で確かめる。
 * 索引を足す前（V3 まで）と後（最新）の2つのデータベースを Flyway で作り、同じデータを入れ、同じ SQL の EXPLAIN を比べる。
 * <p>
 * 行が少ないと、MySQL は索引を使うより表を全部読むほうが安いと見積もる。そこで請求 20,000 件・通知 5,000 件を入れ、
 * ANALYZE TABLE で統計を取り直してから見る（統計は自動でも取り直されるが、その時期に左右されないように）。
 * 見積もりの行数は取り直すたびに少し揺れるので、確かめるのは、どの索引を使うか・表を全部読むか・並べ替えるか、にする。
 * <p>
 * 請求と確認待ちの通知の SQL は、Hibernate が JDBC に渡す形のまま（値は {@code ?}）書き写し、EXPLAIN のときに値を渡す。
 * 写しがアプリの出す SQL と同じであることは {@link ApplicationSqlTest} が確かめる（アプリの条件や並びが変わると、そちらが赤になる）。
 * <p>
 * アプリのデータベース（test）は使わない（ほかのテストと表を共有しない）。データベースを作り直すので root でつなぐ。
 */
class SearchIndexExplainTest {

	/** 請求の1ページ（取引先を結合）。この後に WHERE（条件があれば）と {@link #ORDER_AND_LIMIT} が続く。 */
	private static final String INVOICE_PAGE = "select i1_0.id,i1_0.amount,i1_0.balance,i1_0.customer_id,c1_0.id,"
			+ "c1_0.name,i1_0.due_date,i1_0.status from invoice i1_0 join customer c1_0 on c1_0.id=i1_0.customer_id";

	/** 請求の全件数。この後に WHERE（条件があれば）が続く。 */
	private static final String INVOICE_COUNT = "select count(i1_0.id) from invoice i1_0";

	/** 並び（期日・ID）と、ページ（読み飛ばす件数と件数）。 */
	private static final String ORDER_AND_LIMIT = " order by i1_0.due_date,i1_0.id limit ?,?";

	private static final String WHERE_CUSTOMER = " where i1_0.customer_id=?";

	private static final String WHERE_STATUSES_AND_DUE = " where i1_0.status in (?,?) "
			+ "and i1_0.due_date>=? and i1_0.due_date<=?";

	/** 延滞の一覧の WHERE（{@code OverdueCondition}）。残高のある状態で、期日が今日より前。 */
	private static final String WHERE_OVERDUE = " where i1_0.status in (?,?) and i1_0.due_date<?";

	/** 延滞の一覧を取引先で絞ったときの WHERE（取引先の条件が先に並ぶ）。 */
	private static final String WHERE_OVERDUE_BY_CUSTOMER = " where i1_0.customer_id=? "
			+ "and i1_0.status in (?,?) and i1_0.due_date<?";

	static final String BY_CUSTOMER = INVOICE_PAGE + WHERE_CUSTOMER + ORDER_AND_LIMIT;

	static final String COUNT_BY_CUSTOMER = INVOICE_COUNT + WHERE_CUSTOMER;

	static final String BY_STATUSES_AND_DUE = INVOICE_PAGE + WHERE_STATUSES_AND_DUE + ORDER_AND_LIMIT;

	static final String COUNT_BY_STATUSES_AND_DUE = INVOICE_COUNT + WHERE_STATUSES_AND_DUE;

	static final String BY_ONE_STATUS = INVOICE_PAGE + " where i1_0.status in (?) and i1_0.due_date<=?"
			+ ORDER_AND_LIMIT;

	static final String BY_DUE = INVOICE_PAGE + " where i1_0.due_date>=? and i1_0.due_date<=?" + ORDER_AND_LIMIT;

	static final String NO_CONDITION = INVOICE_PAGE + ORDER_AND_LIMIT;

	static final String OVERDUE = INVOICE_PAGE + WHERE_OVERDUE + ORDER_AND_LIMIT;

	static final String COUNT_OVERDUE = INVOICE_COUNT + WHERE_OVERDUE;

	static final String OVERDUE_BY_CUSTOMER = INVOICE_PAGE + WHERE_OVERDUE_BY_CUSTOMER + ORDER_AND_LIMIT;

	static final String COUNT_OVERDUE_BY_CUSTOMER = INVOICE_COUNT + WHERE_OVERDUE_BY_CUSTOMER;

	/** 残高のある状態（{@code InvoiceStatus.WITH_BALANCE}）。 */
	private static final String UNPAID = "UNPAID";

	private static final String PARTIALLY_PAID = "PARTIALLY_PAID";

	/** 1ページ目の 20 件（LIMIT の読み飛ばす件数と件数）。 */
	private static final int OFFSET = 0;

	private static final int SIZE = 20;

	/**
	 * 延滞の一覧の今日。2025-02-01 にすると延滞は約 170 件（請求の 1%）、2026-11-02 にすると約 3,700 件（18%）になる。
	 * 2025-04-01（約 500 件）では、2つの読み方の見積もりが近いとみており（推論）、統計を取り直すと選ぶ索引が入れ替わることがある
	 * （取り直し 260 回のうち約 17% で ix_invoice_due を選んだ。この日でこのテストを 12 回流すと 7 回が赤で、
	 * 17% より多い理由は突き止めていない。2026-11-22 に確かめた）。
	 */
	private static final String FEW_OVERDUE_TODAY = "2025-02-01";

	private static final String MANY_OVERDUE_TODAY = "2026-11-02";

	/** 確認待ちの通知の1ページ（{@code findByStatusOrderById}）。 */
	static final String PENDING = "select pn1_0.id,pn1_0.amount,pn1_0.applied_invoice_id,pn1_0.invoice_id,"
			+ "pn1_0.notification_id,pn1_0.provider,pn1_0.received_at,pn1_0.status from payment_notification pn1_0 "
			+ "where pn1_0.status=? order by pn1_0.id limit ?,?";

	/** 確認待ちの通知の全件数（Spring Data は {@code count(*)} で数える）。 */
	static final String COUNT_PENDING = "select count(*) from payment_notification pn1_0 where pn1_0.status=?";

	private static final String PENDING_STATUS = "PENDING";

	static JdbcTemplate beforeV4;

	static JdbcTemplate withV4;

	@BeforeAll
	static void prepare() {
		TestcontainersConfiguration.MYSQL.start();
		beforeV4 = migrateAndLoad("explain_before_v4", "3");
		withV4 = migrateAndLoad("explain_with_v4", "latest");
	}

	@Test
	void 取引先で絞ると取引先と期日の索引を期日の順に読み並べ替えない() {
		Object[] args = { 7, OFFSET, SIZE };
		// 前: 外部キーの索引（customer_id だけ）で取引先の請求を拾い、期日の順に並べ替える
		assertThat(invoicePlan(beforeV4, BY_CUSTOMER, args).key()).isEqualTo("fk_invoice_customer");
		assertThat(sorts(beforeV4, BY_CUSTOMER, args)).isTrue();

		assertThat(invoicePlan(withV4, BY_CUSTOMER, args).key()).isEqualTo("ix_invoice_customer_due");
		assertThat(sorts(withV4, BY_CUSTOMER, args)).isFalse();
		assertThat(invoicePlan(withV4, COUNT_BY_CUSTOMER, 7).key()).isEqualTo("ix_invoice_customer_due");
	}

	@Test
	void 状態と期日の範囲で絞ると表を全部読まずに状態と期日の索引の範囲だけを読む() {
		Object[] args = { UNPAID, PARTIALLY_PAID, "2025-03-01", "2025-03-31", OFFSET, SIZE };
		Plan before = invoicePlan(beforeV4, BY_STATUSES_AND_DUE, args);
		assertThat(before.type()).isEqualTo("ALL");
		assertThat(before.key()).isNull();

		Plan after = invoicePlan(withV4, BY_STATUSES_AND_DUE, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_status_due");
		assertThat(after.rows()).isLessThan(before.rows() / 10);
		// 状態を2つ指定すると、状態ごとの範囲を合わせるので、当たった行（数百件）の並べ替えは残る
		assertThat(sorts(withV4, BY_STATUSES_AND_DUE, args)).isTrue();
		// 状態が1つなら、期日の順に読めるので並べ替えない
		Object[] oneStatus = { UNPAID, "2025-03-31", OFFSET, SIZE };
		assertThat(invoicePlan(withV4, BY_ONE_STATUS, oneStatus).key()).isEqualTo("ix_invoice_status_due");
		assertThat(sorts(withV4, BY_ONE_STATUS, oneStatus)).isFalse();
	}

	@Test
	void 状態と期日の範囲で全件数を数えるときは表を読まずに索引だけで数える() {
		Object[] args = { UNPAID, PARTIALLY_PAID, "2025-03-01", "2025-03-31" };
		assertThat(invoicePlan(beforeV4, COUNT_BY_STATUSES_AND_DUE, args).type()).isEqualTo("ALL");

		Plan after = invoicePlan(withV4, COUNT_BY_STATUSES_AND_DUE, args);
		assertThat(after.key()).isEqualTo("ix_invoice_status_due");
		assertThat(after.extra()).contains("Using index");
	}

	@Test
	void 条件を省いた一覧と期日だけの検索は期日の索引を順に読み並べ替えない() {
		Plan before = invoicePlan(beforeV4, NO_CONDITION, OFFSET, SIZE);
		assertThat(before.type()).isEqualTo("ALL");
		assertThat(sorts(beforeV4, NO_CONDITION, OFFSET, SIZE)).isTrue();

		assertThat(invoicePlan(withV4, NO_CONDITION, OFFSET, SIZE).key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(withV4, NO_CONDITION, OFFSET, SIZE)).isFalse();
		Object[] byDue = { "2025-03-01", "2025-03-31", OFFSET, SIZE };
		Plan plan = invoicePlan(withV4, BY_DUE, byDue);
		assertThat(plan.type()).isEqualTo("range");
		assertThat(plan.key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(withV4, BY_DUE, byDue)).isFalse();
	}

	@Test
	void 延滞が少なければ表を全部読まずに状態と期日の索引の範囲だけを読む() {
		Object[] args = { UNPAID, PARTIALLY_PAID, FEW_OVERDUE_TODAY, OFFSET, SIZE };
		Plan before = invoicePlan(beforeV4, OVERDUE, args);
		assertThat(before.type()).isEqualTo("ALL");
		assertThat(before.key()).isNull();

		Plan after = invoicePlan(withV4, OVERDUE, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_status_due");
		assertThat(after.rows()).isLessThan(before.rows() / 10);
		// 状態が2つなので、検索で状態を2つ指定したときと同じく、当たった行の並べ替えは残る
		assertThat(sorts(withV4, OVERDUE, args)).isTrue();
		// 全件数は、表を読まずに索引だけで数える
		Object[] countArgs = { UNPAID, PARTIALLY_PAID, FEW_OVERDUE_TODAY };
		assertThat(invoicePlan(beforeV4, COUNT_OVERDUE, countArgs).type()).isEqualTo("ALL");
		Plan count = invoicePlan(withV4, COUNT_OVERDUE, countArgs);
		assertThat(count.key()).isEqualTo("ix_invoice_status_due");
		assertThat(count.extra()).contains("Using index");
	}

	@Test
	void 延滞が多く期日に散らばっていれば期日の索引を順に読み並べ替えない() {
		// 当たる行が多いと、状態と期日の索引で全部拾って並べ替えるより、期日の順に読んで状態を見ながら 20 件で止まるほうが安いと見積もる、とみている（推論）。
		// このテストが 1 ページの SQL で確かめるのは、使う索引と並べ替えないことまで。20 件で止まることは EXPLAIN では見ていない。
		// テストのデータは、期日の古い新しいで残高ありの割合が変わらない（10 日ずつ見ればどこも約 20%。期日 1 日ごとには 0% か約 50%）ので、期日の順に読めば、すぐに 20 件が見つかる見込み。
		// 本物のデータは古い請求ほど入金済みが多い見込みで、期日の順に読むと 20 件を見つけるまでに多く読むおそれがある（見積もりは散らばりをおおむね一様とみる。測っていない）
		Object[] args = { UNPAID, PARTIALLY_PAID, MANY_OVERDUE_TODAY, OFFSET, SIZE };
		assertThat(invoicePlan(beforeV4, OVERDUE, args).type()).isEqualTo("ALL");

		Plan after = invoicePlan(withV4, OVERDUE, args);
		assertThat(after.key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(withV4, OVERDUE, args)).isFalse();
		// 全件数は、こちらも状態と期日の索引だけで数える
		Plan count = invoicePlan(withV4, COUNT_OVERDUE, UNPAID, PARTIALLY_PAID, MANY_OVERDUE_TODAY);
		assertThat(count.key()).isEqualTo("ix_invoice_status_due");
		assertThat(count.extra()).contains("Using index");
	}

	@Test
	void 延滞の一覧を取引先で絞ると取引先と期日の索引を期日の順に読み並べ替えない() {
		// 延滞の多い今日でも、取引先の請求（100 件）の中を期日の順に読み、状態を見ながら拾う。
		// 取引先 1 の請求は、すべて一部入金（mod(n, 20) = 0）で延滞がある（取引先 7 はすべて入金済みで、延滞が 0 件）
		Object[] args = { 1, UNPAID, PARTIALLY_PAID, MANY_OVERDUE_TODAY, OFFSET, SIZE };
		assertThat(invoicePlan(beforeV4, OVERDUE_BY_CUSTOMER, args).key()).isEqualTo("fk_invoice_customer");
		assertThat(sorts(beforeV4, OVERDUE_BY_CUSTOMER, args)).isTrue();

		Plan after = invoicePlan(withV4, OVERDUE_BY_CUSTOMER, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_customer_due");
		assertThat(sorts(withV4, OVERDUE_BY_CUSTOMER, args)).isFalse();
		// 全件数も、表を全部読まずに取引先と期日の索引で数える
		Plan count = invoicePlan(withV4, COUNT_OVERDUE_BY_CUSTOMER, 1, UNPAID, PARTIALLY_PAID, MANY_OVERDUE_TODAY);
		assertThat(count.type()).isNotEqualTo("ALL");
		assertThat(count.key()).isEqualTo("ix_invoice_customer_due");
	}

	@Test
	void 確認待ちの通知の一覧は状態とIDの索引で確認待ちだけを読む() {
		// 前: 主キーを ID の順にたどり、1行ずつ状態を見る（確認待ちが少ないほど、多くの行を読む）
		Object[] args = { PENDING_STATUS, OFFSET, SIZE };
		Plan before = plan(beforeV4, PENDING, "pn1_0", args);
		assertThat(before.type()).isEqualTo("index");
		assertThat(before.key()).isEqualTo("PRIMARY");

		Plan after = plan(withV4, PENDING, "pn1_0", args);
		assertThat(after.type()).isEqualTo("ref");
		assertThat(after.key()).isEqualTo("ix_payment_notification_status");
		assertThat(sorts(withV4, PENDING, args)).isFalse();
		// 全件数も、表を読まずに索引だけで数える
		assertThat(plan(beforeV4, COUNT_PENDING, "pn1_0", PENDING_STATUS).type()).isEqualTo("ALL");
		assertThat(plan(withV4, COUNT_PENDING, "pn1_0", PENDING_STATUS).extra()).contains("Using index");
	}

	/** EXPLAIN の1行（表ごと）のうち、ここで見る列。 */
	record Plan(String table, String type, String key, long rows, String extra) {

		Plan {
			extra = (extra == null) ? "" : extra;
		}

	}

	/** {@code ?} には {@code args} を順に渡す（MySQL の JDBC ドライバが値を埋めてから送る）。 */
	private static List<Plan> plans(JdbcTemplate jdbc, String sql, Object... args) {
		return jdbc.query("explain " + sql, (rs, i) -> new Plan(rs.getString("table"), rs.getString("type"),
				rs.getString("key"), rs.getLong("rows"), rs.getString("Extra")), args);
	}

	private static Plan plan(JdbcTemplate jdbc, String sql, String table, Object... args) {
		return plans(jdbc, sql, args).stream().filter(p -> table.equals(p.table())).findFirst().orElseThrow();
	}

	private static Plan invoicePlan(JdbcTemplate jdbc, String sql, Object... args) {
		return plan(jdbc, sql, "i1_0", args);
	}

	/** 並べ替え（filesort）をするか。結合では、先に読む表の行に出ることがあるので、全部の行を見る。 */
	private static boolean sorts(JdbcTemplate jdbc, String sql, Object... args) {
		return plans(jdbc, sql, args).stream().anyMatch(p -> p.extra().contains("Using filesort"));
	}

	/** データベースを作り直し、target の版まで Flyway で表を作り、同じデータを入れて統計を取り直す。 */
	private static JdbcTemplate migrateAndLoad(String database, String target) {
		MySQLContainer mysql = TestcontainersConfiguration.MYSQL;
		JdbcTemplate root = new JdbcTemplate(
				new DriverManagerDataSource(mysql.getJdbcUrl(), "root", mysql.getPassword()));
		root.execute("drop database if exists " + database);
		root.execute("create database " + database);
		String url = mysql.getJdbcUrl().replaceFirst("/" + mysql.getDatabaseName() + "(?=[?]|$)", "/" + database);
		DataSource dataSource = new DriverManagerDataSource(url, "root", mysql.getPassword());
		FluentConfiguration flyway = Flyway.configure()
			.dataSource(dataSource)
			.locations("classpath:db/migration")
			.target(target);
		flyway.load().migrate();

		JdbcTemplate jdbc = new JdbcTemplate(dataSource);
		// 取引先 200、請求 20,000（取引先ごとに 100、期日は 2025 年から2年に散らす、入金済み 80%・未入金 15%・一部入金 5%）
		jdbc.update("insert into customer (id, name) select n, concat('取引先', n) from " + SEQUENCE + " where n <= 200");
		jdbc.update("""
				insert into invoice (id, customer_id, amount, balance, due_date, status)
				select n, 1 + mod(n, 200), 10000,
				       case when mod(n, 20) = 0 then 5000 when mod(n, 20) <= 3 then 10000 else 0 end,
				       date_add('2025-01-01', interval mod(n, 730) day),
				       case when mod(n, 20) = 0 then 'PARTIALLY_PAID' when mod(n, 20) <= 3 then 'UNPAID' else 'PAID' end
				from %s where n <= 20000""".formatted(SEQUENCE));
		// 通知 5,000（確認待ち 2%・退けた 2%・入金にした 96%）
		jdbc.update("""
				insert into payment_notification
				       (id, provider, notification_id, invoice_id, amount, status, applied_invoice_id, received_at)
				select n, 'example-pay', concat('evt_', n), 1 + mod(n, 20000), 1000,
				       case when mod(n, 50) = 0 then 'PENDING' when mod(n, 50) = 1 then 'REJECTED' else 'PROCESSED' end,
				       case when mod(n, 50) > 1 then 1 + mod(n, 20000) end, now(6)
				from %s where n <= 5000""".formatted(SEQUENCE));
		jdbc.execute("analyze table customer, invoice, payment_notification");
		return jdbc;
	}

	private static final String DIGITS = "(select 0 n union all select 1 union all select 2 union all select 3 "
			+ "union all select 4 union all select 5 union all select 6 union all select 7 union all select 8 "
			+ "union all select 9)";

	/** 1 から 100,000 までの数の表（0〜9 を5つ掛け合わせる）。 */
	private static final String SEQUENCE = "(select a.n + 10 * b.n + 100 * c.n + 1000 * d.n + 10000 * e.n + 1 n from "
			+ DIGITS + " a, " + DIGITS + " b, " + DIGITS + " c, " + DIGITS + " d, " + DIGITS + " e) seq";

}

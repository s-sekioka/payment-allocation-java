package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.util.List;
import java.util.Properties;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 一覧の SQL に V4・V6 の索引が使われることを、MySQL 8.4 の EXPLAIN で確かめる。
 * 索引を足す前（V3 までに、SQL が選ぶ V6 の列だけを足したもの）と後（最新）の2つのデータベースを Flyway で作り、同じデータを入れ、同じ SQL の EXPLAIN を比べる。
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

	/** アプリの接続の {@code optimizer_switch} の設定（application.properties の connection-init-sql）。ここの接続も同じにする。 */
	static final String OPTIMIZER_SWITCH = "skip_scan=off";

	/**
	 * 請求の1ページ分の ID（条件と並びの列が1つの索引にそろう検索。{@code InvoiceSearchService#pageOf}）。
	 * この後に WHERE（条件があれば）と {@link #ID_ORDER_AND_LIMIT} が続く。請求の本体と取引先は、選んだ ID だけを主キーで別に読む。
	 */
	private static final String INVOICE_IDS = "select i1_0.id from invoice i1_0";

	/** 請求の1ページ（取引先を結合。そろわない検索）。この後に WHERE と {@link #ORDER_AND_LIMIT} が続く。 */
	private static final String INVOICE_PAGE = "select i1_0.id,i1_0.amount,i1_0.balance,i1_0.customer_id,c1_0.id,"
			+ "c1_0.name,i1_0.due_date,i1_0.has_balance,i1_0.status from invoice i1_0 join customer c1_0 on c1_0.id=i1_0.customer_id";

	/** 請求の全件数。この後に WHERE（条件があれば）が続く。 */
	private static final String INVOICE_COUNT = "select count(i1_0.id) from invoice i1_0";

	/** 並び（期日・ID）と、ページ（読み飛ばす件数と件数）。 */
	private static final String ORDER_AND_LIMIT = " order by i1_0.due_date,i1_0.id limit ?,?";

	/** {@link #INVOICE_IDS} に続く並びとページ。{@code 1} は、選ぶ列の 1 つ目（ID）を指す。 */
	private static final String ID_ORDER_AND_LIMIT = " order by i1_0.due_date,1 limit ?,?";

	private static final String WHERE_CUSTOMER = " where i1_0.customer_id=?";

	/** 残高のある状態（未入金・一部入金）と期日の範囲で絞る検索の WHERE。状態の IN でなく V6 の列で比べる（{@code InvoiceSearchCondition}）。 */
	private static final String WHERE_HAS_BALANCE_AND_DUE = " where i1_0.has_balance=? "
			+ "and i1_0.due_date>=? and i1_0.due_date<=?";

	/** 入金済みを含む複数の状態と期日の範囲で絞る検索の WHERE。状態の IN のまま。 */
	private static final String WHERE_STATUSES_AND_DUE = " where i1_0.status in (?,?) "
			+ "and i1_0.due_date>=? and i1_0.due_date<=?";

	/** 延滞の一覧の WHERE（{@code OverdueCondition}）。残高があり（V6 の列）、期日が今日より前。 */
	private static final String WHERE_OVERDUE = " where i1_0.has_balance=? and i1_0.due_date<?";

	/** 延滞の一覧を取引先で絞ったときの WHERE（取引先の条件が先に並ぶ）。 */
	private static final String WHERE_OVERDUE_BY_CUSTOMER = " where i1_0.customer_id=? "
			+ "and i1_0.has_balance=? and i1_0.due_date<?";

	static final String BY_CUSTOMER = INVOICE_IDS + WHERE_CUSTOMER + ID_ORDER_AND_LIMIT;

	static final String COUNT_BY_CUSTOMER = INVOICE_COUNT + WHERE_CUSTOMER;

	static final String BY_HAS_BALANCE_AND_DUE = INVOICE_IDS + WHERE_HAS_BALANCE_AND_DUE + ID_ORDER_AND_LIMIT;

	static final String COUNT_BY_HAS_BALANCE_AND_DUE = INVOICE_COUNT + WHERE_HAS_BALANCE_AND_DUE;

	static final String BY_ONE_STATUS = INVOICE_IDS + " where i1_0.status in (?) and i1_0.due_date<=?"
			+ ID_ORDER_AND_LIMIT;

	static final String BY_STATUSES_AND_DUE = INVOICE_PAGE + WHERE_STATUSES_AND_DUE + ORDER_AND_LIMIT;

	static final String COUNT_BY_STATUSES_AND_DUE = INVOICE_COUNT + WHERE_STATUSES_AND_DUE;

	static final String BY_DUE = INVOICE_IDS + " where i1_0.due_date>=? and i1_0.due_date<=?" + ID_ORDER_AND_LIMIT;

	static final String NO_CONDITION = INVOICE_IDS + ID_ORDER_AND_LIMIT;

	static final String OVERDUE = INVOICE_IDS + WHERE_OVERDUE + ID_ORDER_AND_LIMIT;

	static final String COUNT_OVERDUE = INVOICE_COUNT + WHERE_OVERDUE;

	static final String OVERDUE_BY_CUSTOMER = INVOICE_PAGE + WHERE_OVERDUE_BY_CUSTOMER + ORDER_AND_LIMIT;

	static final String COUNT_OVERDUE_BY_CUSTOMER = INVOICE_COUNT + WHERE_OVERDUE_BY_CUSTOMER;

	/** 未入金の状態。 */
	private static final String UNPAID = "UNPAID";

	/** 入金済みの状態。 */
	private static final String PAID = "PAID";

	/** 1ページ目の 20 件（LIMIT の読み飛ばす件数と件数）。 */
	private static final int OFFSET = 0;

	private static final int SIZE = 20;

	/** 後ろのページで読み飛ばす件数。絞った後の件数（未入金 3,000 件・延滞 約 3,700 件など）より少なくする。 */
	private static final int DEEP_OFFSET = 2_900;

	/**
	 * 延滞の一覧の今日。2025-02-01 にすると延滞は約 170 件（請求の 1%）、2026-11-02 にすると約 3,700 件（18%）になる。
	 * V6 の前は、延滞の多さで選ぶ索引が変わっていた（docs/なぜ/テーマ3_請求の一覧と検索.md の 3 節）。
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

	static JdbcTemplate latest;

	@BeforeAll
	static void prepare() {
		TestcontainersConfiguration.MYSQL.start();
		beforeV4 = migrateAndLoad("explain_before_v4", "3");
		// 1ページを1本で読む SQL は請求の列をすべて選び、残高のある請求を探す SQL は V6 の列で比べるので、V6 の列だけは前にも足す（V6 の索引は足さない）
		beforeV4.execute("alter table invoice add column has_balance boolean generated always as (balance > 0) virtual not null");
		latest = migrateAndLoad("explain_latest", "latest");
	}

	@Test
	void 取引先で絞ると取引先と期日の索引を期日の順に読み並べ替えない() {
		Object[] args = { 7, OFFSET, SIZE };
		// 前: 外部キーの索引（customer_id だけ）で取引先の請求を拾い、期日の順に並べ替える
		assertThat(invoicePlan(beforeV4, BY_CUSTOMER, args).key()).isEqualTo("fk_invoice_customer");
		assertThat(sorts(beforeV4, BY_CUSTOMER, args)).isTrue();

		assertThat(invoicePlan(latest, BY_CUSTOMER, args).key()).isEqualTo("ix_invoice_customer_due");
		assertThat(sorts(latest, BY_CUSTOMER, args)).isFalse();
		assertThat(invoicePlan(latest, COUNT_BY_CUSTOMER, 7).key()).isEqualTo("ix_invoice_customer_due");
	}

	@Test
	void 残高のある状態と期日の範囲で絞ると残高ありの索引の範囲を期日の順に読み並べ替えない() {
		Object[] args = { true, "2025-03-01", "2025-03-31", OFFSET, SIZE };
		Plan before = invoicePlan(beforeV4, BY_HAS_BALANCE_AND_DUE, args);
		assertThat(before.type()).isEqualTo("ALL");
		assertThat(before.key()).isNull();

		Plan after = invoicePlan(latest, BY_HAS_BALANCE_AND_DUE, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_has_balance_due");
		assertThat(after.rows()).isLessThan(before.rows() / 10);
		assertThat(sorts(latest, BY_HAS_BALANCE_AND_DUE, args)).isFalse();
		// 状態が1つなら、状態と期日の索引を期日の順に読む
		Object[] oneStatus = { UNPAID, "2025-03-31", OFFSET, SIZE };
		assertThat(invoicePlan(latest, BY_ONE_STATUS, oneStatus).key()).isEqualTo("ix_invoice_status_due");
		assertThat(sorts(latest, BY_ONE_STATUS, oneStatus)).isFalse();
	}

	@Test
	void 入金済みを含む複数の状態と期日の範囲で絞ると期日の索引の範囲を期日の順に読み並べ替えない() {
		Object[] args = { UNPAID, PAID, "2025-03-01", "2025-03-31", OFFSET, SIZE };
		assertThat(invoicePlan(beforeV4, BY_STATUSES_AND_DUE, args).type()).isEqualTo("ALL");
		assertThat(sorts(beforeV4, BY_STATUSES_AND_DUE, args)).isTrue();

		// type が index なら、期日の範囲に入らず索引を頭から全部たどっている（ID だけを先に選ぶ形だと、請求が多いときにこれを選ばれた）
		Plan after = invoicePlan(latest, BY_STATUSES_AND_DUE, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(latest, BY_STATUSES_AND_DUE, args)).isFalse();
		// 全件数は、状態ごとの期日の範囲を、表を読まずに索引だけで数える
		Plan count = invoicePlan(latest, COUNT_BY_STATUSES_AND_DUE, UNPAID, PAID, "2025-03-01", "2025-03-31");
		assertThat(count.type()).isEqualTo("range");
		assertThat(count.key()).isEqualTo("ix_invoice_status_due");
		assertThat(count.extras()).contains("Using index");
	}

	@Test
	void 残高のある状態と期日の範囲で全件数を数えるときは表を読まずに索引だけで数える() {
		Object[] args = { true, "2025-03-01", "2025-03-31" };
		assertThat(invoicePlan(beforeV4, COUNT_BY_HAS_BALANCE_AND_DUE, args).type()).isEqualTo("ALL");

		Plan after = invoicePlan(latest, COUNT_BY_HAS_BALANCE_AND_DUE, args);
		assertThat(after.key()).isEqualTo("ix_invoice_has_balance_due");
		assertThat(after.extras()).contains("Using index");
	}

	@Test
	void 条件を省いた一覧と期日だけの検索は期日の索引を順に読み並べ替えない() {
		Plan before = invoicePlan(beforeV4, NO_CONDITION, OFFSET, SIZE);
		assertThat(before.type()).isEqualTo("ALL");
		assertThat(sorts(beforeV4, NO_CONDITION, OFFSET, SIZE)).isTrue();

		assertThat(invoicePlan(latest, NO_CONDITION, OFFSET, SIZE).key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(latest, NO_CONDITION, OFFSET, SIZE)).isFalse();
		Object[] byDue = { "2025-03-01", "2025-03-31", OFFSET, SIZE };
		Plan plan = invoicePlan(latest, BY_DUE, byDue);
		assertThat(plan.type()).isEqualTo("range");
		assertThat(plan.key()).isEqualTo("ix_invoice_due");
		assertThat(sorts(latest, BY_DUE, byDue)).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { FEW_OVERDUE_TODAY, MANY_OVERDUE_TODAY })
	void 延滞の一覧は多くても少なくても残高ありの索引を期日の順に読み並べ替えない(String today) {
		Object[] args = { true, today, OFFSET, SIZE };
		assertThat(invoicePlan(beforeV4, OVERDUE, args).type()).isEqualTo("ALL");
		assertThat(sorts(beforeV4, OVERDUE, args)).isTrue();

		Plan after = invoicePlan(latest, OVERDUE, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_has_balance_due");
		assertThat(sorts(latest, OVERDUE, args)).isFalse();
		// 全件数は、表を読まずに索引だけで数える
		assertThat(invoicePlan(beforeV4, COUNT_OVERDUE, true, today).type()).isEqualTo("ALL");
		Plan count = invoicePlan(latest, COUNT_OVERDUE, true, today);
		assertThat(count.key()).isEqualTo("ix_invoice_has_balance_due");
		assertThat(count.extras()).contains("Using index");
	}

	@Test
	void 古い請求がすべて入金済みでも延滞の1ページは請求を1ページ分しか読まない() {
		// 本物に近い分布: 期日が 2026-09-01 より前の請求（約 83%）はすべて入金済みで、残高があるのは新しい請求だけ。
		// 状態の IN で絞る形だと、期日の索引を古いほうから読み、入金済みの請求をすべて読み飛ばしてから 20 件を見つけていた
		JdbcTemplate skewed = migrateAndLoad("explain_skewed", "latest");
		skewed.update("update invoice set balance = if(due_date < '2026-09-01', 0, amount), "
				+ "status = if(due_date < '2026-09-01', 'PAID', 'UNPAID')");
		skewed.execute("analyze table invoice");

		// EXPLAIN は見積もりだけなので、実際に流して、読んだ行の数を数える
		assertThat(rowsRead(skewed, OVERDUE, true, MANY_OVERDUE_TODAY, OFFSET, SIZE)).isLessThanOrEqualTo(SIZE);
	}

	@Test
	void 後ろのページまで読み飛ばす行を索引の中だけで済ませ請求の本体を引かない() {
		// 請求の本体を引くと、読み飛ばす行のぶんだけ主キーの索引を引き直し、後ろのページほど遅くなる（docs/なぜ/テーマ3_請求の一覧と検索.md の 3 節）
		readsOnlyIndex("ix_invoice_due", NO_CONDITION, DEEP_OFFSET, SIZE);
		readsOnlyIndex("ix_invoice_due", BY_DUE, "2025-01-01", "2026-12-31", DEEP_OFFSET, SIZE);
		readsOnlyIndex("ix_invoice_status_due", BY_ONE_STATUS, UNPAID, "2026-12-31", DEEP_OFFSET, SIZE);
		readsOnlyIndex("ix_invoice_has_balance_due", BY_HAS_BALANCE_AND_DUE, true, "2025-01-01", "2026-12-31",
				DEEP_OFFSET, SIZE);
		readsOnlyIndex("ix_invoice_has_balance_due", OVERDUE, true, MANY_OVERDUE_TODAY, DEEP_OFFSET, SIZE);
		readsOnlyIndex("ix_invoice_customer_due", BY_CUSTOMER, 7, 80, SIZE);
	}

	@Test
	void 延滞の一覧を取引先で絞ると取引先と期日の索引を期日の順に読み並べ替えない() {
		// 延滞の多い今日でも、取引先の請求（100 件）の中を期日の順に読み、残高を見ながら拾う。
		// 取引先 1 の請求は、すべて一部入金（mod(n, 20) = 0）で延滞がある（取引先 7 はすべて入金済みで、延滞が 0 件）
		Object[] args = { 1, true, MANY_OVERDUE_TODAY, OFFSET, SIZE };
		assertThat(invoicePlan(beforeV4, OVERDUE_BY_CUSTOMER, args).key()).isEqualTo("fk_invoice_customer");
		assertThat(sorts(beforeV4, OVERDUE_BY_CUSTOMER, args)).isTrue();

		Plan after = invoicePlan(latest, OVERDUE_BY_CUSTOMER, args);
		assertThat(after.type()).isEqualTo("range");
		assertThat(after.key()).isEqualTo("ix_invoice_customer_due");
		assertThat(sorts(latest, OVERDUE_BY_CUSTOMER, args)).isFalse();
		// 全件数も、表を全部読まずに取引先と期日の索引で数える
		Plan count = invoicePlan(latest, COUNT_OVERDUE_BY_CUSTOMER, 1, true, MANY_OVERDUE_TODAY);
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

		Plan after = plan(latest, PENDING, "pn1_0", args);
		assertThat(after.type()).isEqualTo("ref");
		assertThat(after.key()).isEqualTo("ix_payment_notification_status");
		assertThat(sorts(latest, PENDING, args)).isFalse();
		// 全件数も、表を読まずに索引だけで数える
		assertThat(plan(beforeV4, COUNT_PENDING, "pn1_0", PENDING_STATUS).type()).isEqualTo("ALL");
		assertThat(plan(latest, COUNT_PENDING, "pn1_0", PENDING_STATUS).extras()).contains("Using index");
	}

	/** EXPLAIN の1行（表ごと）のうち、ここで見る列。 */
	record Plan(String table, String type, String key, long rows, String extra) {

		Plan {
			extra = (extra == null) ? "" : extra;
		}

		/**
		 * Extra を 1 つずつに分けたもの。{@code Using index}（表を読まずに索引だけで済む）は、文字を含むかで見ると
		 * {@code Using index condition} や {@code Using index for skip scan} にも当たるので、分けてから比べる。
		 */
		List<String> extras() {
			return List.of(extra.split("; "));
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

	/** その索引だけで読み（請求の本体を引かない）、並べ替えないことを確かめる。 */
	private static void readsOnlyIndex(String key, String sql, Object... args) {
		Plan plan = invoicePlan(latest, sql, args);
		assertThat(plan.key()).as(sql).isEqualTo(key);
		assertThat(plan.extras()).as(sql).contains("Using index");
		assertThat(sorts(latest, sql, args)).as("並べ替え: %s", sql).isFalse();
	}

	/** 並べ替え（filesort）をするか。結合では、先に読む表の行に出ることがあるので、全部の行を見る。 */
	private static boolean sorts(JdbcTemplate jdbc, String sql, Object... args) {
		return plans(jdbc, sql, args).stream().anyMatch(p -> p.extra().contains("Using filesort"));
	}

	/**
	 * SQL を実際に流し、索引を順にたどって読んだ行（{@code Handler_read_next}）と、表を頭から読んだ行（{@code Handler_read_rnd_next}）の合計を返す。
	 * 前者だけだと、表を全部読む形になっても 0 のままで気づけない。数えるのは接続ごとなので、1 つの接続で流す。
	 */
	private static long rowsRead(JdbcTemplate jdbc, String sql, Object... args) {
		return jdbc.execute((Connection connection) -> {
			JdbcTemplate session = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
			session.execute("flush status");
			assertThat(session.queryForList(sql, args)).hasSize(SIZE);
			return session.query(
					"show session status where Variable_name in ('Handler_read_next', 'Handler_read_rnd_next')",
					(rs, i) -> rs.getLong("Value")).stream().mapToLong(Long::longValue).sum();
		});
	}

	/** データベースを作り直し、target の版まで Flyway で表を作り、同じデータを入れて統計を取り直す。 */
	private static JdbcTemplate migrateAndLoad(String database, String target) {
		MySQLContainer mysql = TestcontainersConfiguration.MYSQL;
		JdbcTemplate root = new JdbcTemplate(
				new DriverManagerDataSource(mysql.getJdbcUrl(), "root", mysql.getPassword()));
		root.execute("drop database if exists " + database);
		root.execute("create database " + database);
		String url = mysql.getJdbcUrl().replaceFirst("/" + mysql.getDatabaseName() + "(?=[?]|$)", "/" + database);
		DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "root", mysql.getPassword());
		// アプリの接続と同じ設定で EXPLAIN にかける（MySQL の JDBC ドライバが、つないだときに SET SESSION する）
		Properties session = new Properties();
		session.setProperty("sessionVariables", "optimizer_switch='" + OPTIMIZER_SWITCH + "'");
		dataSource.setConnectionProperties(session);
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

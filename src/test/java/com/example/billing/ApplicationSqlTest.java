package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import com.example.billing.SqlRecorder.Recorded;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 請求の検索・延滞の一覧・確認待ちの通知の一覧で、アプリが実際に出す SQL を Hibernate の仕組み（{@link SqlRecorder}）で捕まえて確かめる。
 * <ul>
 * <li>{@link SearchIndexExplainTest} が EXPLAIN にかけている写しと、同じ SQL であること。写しが索引を使うことはそちらで確かめているので、
 * 2つ合わせて「アプリの SQL が索引を使う」と言える（テストのデータで。全件数は写しのある分）。アプリの条件や並びを変えると、ここが赤になる（写しと EXPLAIN を見直す合図）
 * <li>条件の値は SQL の文に埋め込まず、バインド変数（{@code ?}）で渡すこと（SQL インジェクションの確かめ）
 * </ul>
 * 写しと比べるのは、1ページを選ぶ SQL（ID だけを先に選ぶ検索では ID を選ぶ SQL、1本で読む検索では請求の1ページ）と全件数。
 * 先に選んだ ID の請求を読む SQL は主キーで引くので、写しを置かない。
 * 写しと比べる要求と、値の渡し方を見る要求は {@code page=1} にする。請求や通知が無くても、読み飛ばしのある空のページなら Spring Data が全件数の SQL も出すので、2本とも捕まえられる。
 */
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true", SqlRecorder.PROPERTY })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, MutableClock.Config.class })
class ApplicationSqlTest {

	/** 入力の値。SQL の文に出てこないことを確かめるので、ほかの数や日付と紛れない値にする。 */
	private static final String CUSTOMER_ID = "987654";

	private static final String DUE_FROM = "2025-03-01";

	private static final String DUE_TO = "2025-03-31";

	/** テストの時計の今日（日本の日付）。延滞の一覧の条件の値になる。 */
	private static final String TODAY = "2026-11-02";

	/** 確認待ちの通知の一覧の条件の値（状態の名前）。 */
	private static final String PENDING = "PENDING";

	@Autowired
	MockMvc mvc;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(Instant.parse(TODAY + "T03:00:00Z"));
	}

	static Stream<Arguments> 一覧の要求とEXPLAINにかけている写し() {
		return Stream.of(
				Arguments.of("/invoices?customerId=" + CUSTOMER_ID,
						List.of(SearchIndexExplainTest.BY_CUSTOMER, SearchIndexExplainTest.COUNT_BY_CUSTOMER)),
				Arguments.of("/invoices?status=UNPAID,PARTIALLY_PAID&dueFrom=" + DUE_FROM + "&dueTo=" + DUE_TO,
						List.of(SearchIndexExplainTest.BY_HAS_BALANCE_AND_DUE,
								SearchIndexExplainTest.COUNT_BY_HAS_BALANCE_AND_DUE)),
				Arguments.of("/invoices?status=UNPAID&dueTo=" + DUE_TO, List.of(SearchIndexExplainTest.BY_ONE_STATUS)),
				Arguments.of("/invoices?status=UNPAID,PAID&dueFrom=" + DUE_FROM + "&dueTo=" + DUE_TO,
						List.of(SearchIndexExplainTest.BY_STATUSES_AND_DUE,
								SearchIndexExplainTest.COUNT_BY_STATUSES_AND_DUE)),
				Arguments.of("/invoices?dueFrom=" + DUE_FROM + "&dueTo=" + DUE_TO,
						List.of(SearchIndexExplainTest.BY_DUE)),
				Arguments.of("/invoices", List.of(SearchIndexExplainTest.NO_CONDITION)),
				Arguments.of("/invoices/overdue",
						List.of(SearchIndexExplainTest.OVERDUE, SearchIndexExplainTest.COUNT_OVERDUE)),
				Arguments.of("/invoices/overdue?customerId=" + CUSTOMER_ID, List.of(
						SearchIndexExplainTest.OVERDUE_BY_CUSTOMER, SearchIndexExplainTest.COUNT_OVERDUE_BY_CUSTOMER)),
				Arguments.of("/payment-notifications?status=PENDING",
						List.of(SearchIndexExplainTest.PENDING, SearchIndexExplainTest.COUNT_PENDING)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("一覧の要求とEXPLAINにかけている写し")
	void アプリが出す一覧のSQLはEXPLAINにかけている写しと同じ(String url, List<String> explained) throws Throwable {
		List<String> sqls = sqlsOf(url + (url.contains("?") ? "&" : "?") + "page=1");

		// 写しが1本だけのもの（全件数の写しが無いもの）は、1ページを読む SQL だけを比べる
		assertThat(sqls.subList(0, explained.size())).containsExactlyElementsOf(explained);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("一覧の要求とEXPLAINにかけている写し")
	void 条件の値はSQLの文に埋め込まずバインド変数で渡す(String url, List<String> explained) throws Throwable {
		List<String> sqls = sqlsOf(url + (url.contains("?") ? "&" : "?") + "page=1");

		assertThat(sqls).hasSize(2).allSatisfy(sql -> {
			assertThat(sql).doesNotContain("'"); // 文字列の値を1つも埋め込んでいない
			assertThat(sql).doesNotContain(CUSTOMER_ID, DUE_FROM, DUE_TO, TODAY, "UNPAID", "PARTIALLY_PAID",
					"PAID", PENDING);
		});
		// 1ページを読む SQL は、読み飛ばす件数と件数もバインド変数で渡す
		assertThat(sqls.get(0)).endsWith(" limit ?,?");
	}

	@ParameterizedTest(name = "{0}: ID を先に選ぶ={1}")
	@CsvSource(delimiter = '|', textBlock = """
			/invoices                                                   | true
			/invoices?dueTo=2025-03-31                                  | true
			/invoices?customerId=7                                      | true
			/invoices?customerId=7&dueTo=2025-03-31                     | true
			/invoices?status=PAID                                       | true
			/invoices?status=UNPAID&dueTo=2025-03-31                    | true
			/invoices?status=UNPAID,PARTIALLY_PAID                      | true
			/invoices?status=UNPAID,PARTIALLY_PAID&dueTo=2025-03-31     | true
			/invoices/overdue                                           | true
			/invoices?status=UNPAID,PAID                                | false
			/invoices?status=UNPAID,PAID&dueTo=2025-03-31               | false
			/invoices?status=UNPAID,PARTIALLY_PAID,PAID                 | false
			/invoices?customerId=7&status=UNPAID                        | false
			/invoices?customerId=7&status=UNPAID,PARTIALLY_PAID         | false
			/invoices?customerId=7&status=UNPAID,PAID&dueTo=2025-03-31  | false
			/invoices/overdue?customerId=7                              | false
			""")
	void 条件と並びの列が1つの索引にそろう検索だけIDを先に選びほかは1本で読む(String url, boolean idsFirst) throws Throwable {
		String page = sqlsOf(url).get(0);

		assertThat(page).startsWith(idsFirst ? "select i1_0.id from invoice i1_0" : "select i1_0.id,i1_0.amount,");
	}

	@Test
	void アプリの接続はEXPLAINにかけるときと同じくskip_scanの計画を選ばせない() {
		assertThat(jdbc.queryForObject("select @@session.optimizer_switch", String.class).split(","))
			.contains(SearchIndexExplainTest.OPTIMIZER_SWITCH);
	}

	@ParameterizedTest
	@ValueSource(strings = { "/invoices?customerId=1 OR 1=1", "/invoices?status=UNPAID') OR ('1'='1",
			"/invoices?dueFrom=2025-03-01' OR '1'='1", "/invoices/overdue?customerId=1;DROP TABLE invoice" })
	void SQLを混ぜた条件は型に変えられないので400にしSQLを出さない(String url) throws Throwable {
		List<Recorded> recorded = SqlRecorder.record(() -> mvc.perform(get(url)).andExpect(status().isBadRequest()));

		assertThat(recorded).isEmpty();
	}

	private List<String> sqlsOf(String url) throws Throwable {
		return SqlRecorder.record(() -> mvc.perform(get(url)).andExpect(status().isOk()))
			.stream()
			.map(Recorded::sql)
			.toList();
	}

}

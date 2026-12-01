package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import com.example.billing.SqlRecorder.Recorded;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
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
 * どの要求も {@code page=1} にする。請求や通知が無くても、読み飛ばしのある空のページなら Spring Data が全件数の SQL も出すので、2本とも捕まえられる。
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
						List.of(SearchIndexExplainTest.BY_STATUSES_AND_DUE,
								SearchIndexExplainTest.COUNT_BY_STATUSES_AND_DUE)),
				Arguments.of("/invoices?status=UNPAID&dueTo=" + DUE_TO, List.of(SearchIndexExplainTest.BY_ONE_STATUS)),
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
					PENDING);
		});
		// 1ページを読む SQL は、読み飛ばす件数と件数もバインド変数で渡す
		assertThat(sqls.get(0)).endsWith(" limit ?,?");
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

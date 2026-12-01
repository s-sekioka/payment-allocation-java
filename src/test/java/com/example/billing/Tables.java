package com.example.billing;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * テストの前に表を空にする。外部キーの子から順に消す。最初の呼び出しで採番の始まりを離す DDL を流し、暗黙にコミットするので、
 * テストのトランザクションの中で呼ばない。
 */
public final class Tables {

	private static final List<String> CHILD_FIRST = List.of("allocation", "payment", "payment_notification",
			"audit_log", "invoice", "customer");

	// 種類の違う ID（取引先・請求・入金・通知）が同じ値だと、ID を取り違えるコード（応答で請求の ID と取引先の ID を
	// 入れ替えるなど）でもテストが緑のまま通る。delete では採番が戻らないので、一度離せば後の delete の後も範囲は離れたまま。
	// だから最初の 1 回だけ流す（取引先は既定の 1 から）。MySQL 8.4.13 で、付け直さないと 4 表とも delete の後も
	// 続きから進むことを確かめた。
	// - ALTER に今の最大以下の値を入れると黙って「最大+1」になるので、必ず delete の後で流す
	// - 1 つの表を 1 回の実行で 100 万行作ると範囲が重なる
	// - 離すのは ID が API の応答に出る表だけ（allocation・audit_log の ID は応答に出ない）
	private static final Map<String, Long> FIRST_ID = Map.of("invoice", 1_000_000L, "payment", 2_000_000L,
			"payment_notification", 3_000_000L);

	// 最初の 1 回を済ませた印。寿命はコンテナと同じ前提（コンテナは TestcontainersConfiguration.MYSQL の static で
	// JVM に 1 つ。PIT が JVM ごとにコンテナを立て直すときは印も消えるので合う）。前提が崩れる場面は
	// TestcontainersConfiguration.MYSQL のコメントにある
	private static boolean firstIdsSet;

	private Tables() {
	}

	public static void clear(JdbcTemplate jdbc) {
		CHILD_FIRST.forEach(table -> jdbc.update("delete from " + table));
		if (!firstIdsSet) {
			FIRST_ID.forEach((table, firstId) -> jdbc.execute("alter table " + table + " auto_increment = " + firstId));
			firstIdsSet = true;
		}
	}

}

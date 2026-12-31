package com.example.billing;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.function.Executable;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * アプリが実際に出す SQL を、頼んだ間だけ書き留める（Hibernate の {@link StatementInspector}。新しい依存は要らない）。
 * SQL は JDBC に渡す形のまま（条件の値は {@code ?}）で、そのときトランザクションの中だったか・読むだけだったかも一緒に残す。
 * <p>
 * Hibernate がこのクラスを作るので、テストのクラスに {@link #PROPERTY} を付けて使う。書き留める先はスレッドごとなので、
 * MockMvc のように、テストと同じスレッドで要求を処理するときに使える。
 */
public class SqlRecorder implements StatementInspector {

	/** {@code @SpringBootTest(properties = ...)} に付ける。 */
	public static final String PROPERTY = "spring.jpa.properties.hibernate.session_factory.statement_inspector="
			+ "com.example.billing.SqlRecorder";

	private static final ThreadLocal<Recording> RECORDING = new ThreadLocal<>();

	/** 書き留めた SQL の 1 本。 */
	public record Recorded(String sql, boolean inTransaction, boolean readOnly) {
	}

	/** 書き留める先と、SQL を出す直前に呼ぶもの。 */
	private record Recording(List<Recorded> recorded, Consumer<String> beforeSql) {
	}

	/** {@code action} の間に出た SQL を、出た順に返す。 */
	public static List<Recorded> record(Executable action) throws Throwable {
		return record(sql -> {
		}, action);
	}

	/**
	 * {@link #record(Executable)} と同じ。さらに、SQL を DB に出す直前に、その SQL を渡して {@code beforeSql} を呼ぶ。
	 * 同じスレッドで割り込むので、「この SQL の前に別の接続が変えた」を待ち合わせなしで作れる。
	 */
	public static List<Recorded> record(Consumer<String> beforeSql, Executable action) throws Throwable {
		List<Recorded> recorded = new ArrayList<>();
		RECORDING.set(new Recording(recorded, beforeSql));
		try {
			action.execute();
		}
		finally {
			RECORDING.remove();
		}
		return List.copyOf(recorded);
	}

	@Override
	public String inspect(String sql) {
		Recording recording = RECORDING.get();
		if (recording != null) {
			recording.recorded().add(new Recorded(sql, TransactionSynchronizationManager.isActualTransactionActive(),
					TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
			recording.beforeSql().accept(sql);
		}
		return sql;
	}

}

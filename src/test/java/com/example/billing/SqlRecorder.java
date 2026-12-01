package com.example.billing;

import java.util.ArrayList;
import java.util.List;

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

	private static final ThreadLocal<List<Recorded>> RECORDING = new ThreadLocal<>();

	/** 書き留めた SQL の 1 本。 */
	public record Recorded(String sql, boolean inTransaction, boolean readOnly) {
	}

	/** {@code action} の間に出た SQL を、出た順に返す。 */
	public static List<Recorded> record(Executable action) throws Throwable {
		List<Recorded> recorded = new ArrayList<>();
		RECORDING.set(recorded);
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
		List<Recorded> recorded = RECORDING.get();
		if (recorded != null) {
			recorded.add(new Recorded(sql, TransactionSynchronizationManager.isActualTransactionActive(),
					TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
		}
		return sql;
	}

}

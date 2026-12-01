package com.example.billing;

import java.util.Map;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	// ロックの待ちを見るテストが root で別の接続を張るので、public にしている。root のパスワードは利用者と同じ
	// （MySQLContainer が MYSQL_PASSWORD と MYSQL_ROOT_PASSWORD に同じ値を入れる。testcontainers-mysql 2.0.5 で確かめた）。
	// テストのクラスごとに Spring のコンテキストが変わっても、MySQL のコンテナは1つを使い回す（立ち上げが遅いため）。
	// テストは 1 つの JVM の中で順に流す前提。Tables.clear は全部の表を消し、ロックの待ちを見るテストはサーバー全体の
	// performance_schema.data_lock_waits を数えるので、同じコンテナでテストを並列に流すと互いに乱す。さらに Tables は
	// 「最初の 1 回だけ採番を離す」印を JVM の static に持つので、コンテキストごとにコンテナを立てると、印は立ったままで
	// 新しい DB の採番は 1 から始まり、範囲が黙って重なる。テストを並列にする、コンテナを JVM の間で使い回す、
	// コンテキストごとにコンテナを立てるときは、Tables.clear で全部の表を消すこと・data_lock_waits を数えるテスト・
	// Tables の採番の印を一緒に見直す
	// データはディスクでなくメモリ（tmpfs）に置く。PIT は変異を流す JVM ごとにコンテナを立て直すので、
	// 立ち上げの初期化と書き込みが速いほど全体が縮む。テストのデータは、終わったら消えてよい
	public static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
		.withTmpFs(Map.of("/var/lib/mysql", "rw"));

	@Bean
	@ServiceConnection
	MySQLContainer mysqlContainer() {
		return MYSQL;
	}

}

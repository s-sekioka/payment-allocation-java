import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * テーマ4の測り方。同じ請求に、払いすぎになる手入力の入金を同時に送り、1 件ずつの応答時間と応答の状態を出す。
 * JDK だけで動く（負荷試験の専用の道具は入れない。docs/なぜ/テーマ4_障害の調査.md）。
 *
 * <pre>
 * ./gradlew bootTestRun                     # 別の端末でアプリを起動しておく
 * java scripts/ConcurrentPayments.java      # 既定は http://localhost:8080 に 20 件
 * java scripts/ConcurrentPayments.java http://localhost:8080 10
 * </pre>
 *
 * 請求は 1,000 円で作り、どの入金も 2,000 円にする（すべて払いすぎの 409 になり、失敗の監査を書く経路を通る）。
 */
public class ConcurrentPayments {

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

	public static void main(String[] args) throws Exception {
		String base = args.length > 0 ? args[0] : "http://localhost:8080";
		int concurrent = args.length > 1 ? Integer.parseInt(args[1]) : 20;

		long customerId = idOf(post(base + "/customers", "{\"name\": \"測定用の取引先\"}"));
		long invoiceId = idOf(post(base + "/invoices",
				"{\"customerId\": " + customerId + ", \"amount\": 1000, \"dueDate\": \"2026-11-30\"}"));
		String payment = "{\"amount\": 2000, \"paidOn\": \"2026-10-01\"}";

		CountDownLatch start = new CountDownLatch(1);
		List<Future<long[]>> results = new ArrayList<>();
		long begin;
		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				results.add(pool.submit(() -> {
					start.await();
					long t0 = System.nanoTime();
					HttpResponse<String> response = send(base + "/invoices/" + invoiceId + "/payments", payment);
					return new long[] { (System.nanoTime() - t0) / 1_000_000, response.statusCode() };
				}));
			}
			begin = System.nanoTime();
			start.countDown();
		}
		long totalMs = (System.nanoTime() - begin) / 1_000_000;

		List<Long> millis = new ArrayList<>();
		Map<Long, Integer> statuses = new TreeMap<>();
		for (Future<long[]> result : results) {
			long[] r = result.get();
			millis.add(r[0]);
			statuses.merge(r[1], 1, Integer::sum);
		}
		millis.sort(null);
		System.out.println("請求の ID: " + invoiceId + "  同時の数: " + concurrent);
		System.out.println("応答の状態: " + statuses);
		System.out.println("応答時間（ms、短い順）: " + millis);
		System.out.println("最大: " + millis.getLast() + " ms  中央: " + millis.get(millis.size() / 2) + " ms  全体: "
				+ totalMs + " ms");
	}

	private static String post(String url, String json) throws Exception {
		HttpResponse<String> response = send(url, json);
		if (response.statusCode() != 201) {
			throw new IllegalStateException(url + " が " + response.statusCode() + ": " + response.body());
		}
		return response.body();
	}

	private static HttpResponse<String> send(String url, String json) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(180))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json))
			.build();
		return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static long idOf(String json) {
		Matcher m = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(json);
		if (!m.find()) {
			throw new IllegalStateException("id が無い: " + json);
		}
		return Long.parseLong(m.group(1));
	}

}

package com.example.billing.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 業務の日付の決まりをまとめる。(1) 日付は日本の日付（Asia/Tokyo）で数える（振込日・延滞の「今日」）。DB の時刻は UTC で持つ（application.properties）。
 * 日本の 0:00 は UTC の前日 15:00 なので、UTC のまま日付にすると、日本の朝 9 時までは前の日になる。
 * (2) 業務の日付（振込日・期日）として受ける範囲（{@link #MIN_DATE}〜{@link #MAX_DATE}。DB の DATE が保証する範囲）を持つ。
 */
public final class BusinessDate {

	public static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");

	/**
	 * 業務の日付（振込日・期日）として受ける下限。MySQL の DATE が保証する範囲の下限。これより前の日付は、応答と DB で別の日付になりうる
	 * （日付を {@code java.sql.Date} で渡していたときは、年 0 以前が DB で別の年になった。今は通さない設定にしてある
	 * （application.properties の hibernate.type.java_time_use_direct_jdbc）。今の設定で年 0 以前がどうなるかは確かめていない）。
	 * 業務の下限ではないので、前払いも過去の期日もこの日まで受ける。
	 */
	public static final LocalDate MIN_DATE = LocalDate.of(1000, 1, 1);

	/**
	 * 業務の日付（振込日・期日）として受ける上限。MySQL の DATE が保証する範囲の上限で、{@link #MIN_DATE} と対になる。
	 * 業務の上限ではない（振込日は別に未来を断る）。
	 */
	public static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);

	private BusinessDate() {
	}

	/** 業務の日付として受ける範囲（{@link #MIN_DATE}〜{@link #MAX_DATE}、両端を含む）に入っているか。 */
	public static boolean isWithinRange(LocalDate date) {
		return !date.isBefore(MIN_DATE) && !date.isAfter(MAX_DATE);
	}

	/** その瞬間の、日本の日付。 */
	public static LocalDate of(Instant instant) {
		return LocalDate.ofInstant(instant, ZONE);
	}

}

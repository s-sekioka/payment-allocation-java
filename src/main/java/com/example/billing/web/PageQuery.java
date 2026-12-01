package com.example.billing.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * 一覧の API のページの指定。{@code page} は 0 始まり、{@code size} は既定 20・上限 100。
 * 上限を超えた size は、黙って 100 に丸めずに 400 にする（呼ぶ側が、全部を受け取ったと思い込まないように）。
 * 請求の検索・延滞の一覧・確認待ちの通知の一覧で使う。
 */
public record PageQuery(@PositiveOrZero @Max(MAX_PAGE) Integer page, @Positive @Max(MAX_SIZE) Integer size) {

	public static final int DEFAULT_SIZE = 20;

	public static final int MAX_SIZE = 100;

	/**
	 * 読み飛ばす件数（page × size）が int に収まる上限。Spring Data は読み飛ばす件数を int にして JPA に渡し、
	 * 収まらないと例外（500）になるので、手前の 400 で止める。
	 */
	public static final int MAX_PAGE = Integer.MAX_VALUE / MAX_SIZE;

	/** 省いた項目は既定にする（検証はこの後に、既定を入れた値で行われる）。 */
	public PageQuery {
		page = (page == null) ? 0 : page;
		size = (size == null) ? DEFAULT_SIZE : size;
	}

}

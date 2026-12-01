package com.example.billing.time;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 「今」をこの Bean から取る（入金を受け付けた時刻、監査の記録の時刻、延滞を数える今日）。テストでは固定の時計に差し替える。
 * 日付にするときは、時計の時間帯に頼らず {@link BusinessDate#of} で日本の日付にする。
 */
@Configuration(proxyBeanMethods = false)
class ClockConfiguration {

	@Bean
	Clock clock() {
		return Clock.system(BusinessDate.ZONE);
	}

}

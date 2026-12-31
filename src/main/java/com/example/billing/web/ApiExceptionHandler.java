package com.example.billing.web;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import com.example.billing.customer.CustomerNotFoundException;
import com.example.billing.invoice.DueDateAfterMaximumException;
import com.example.billing.invoice.DueDateBeforeMinimumException;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.payment.FuturePaidOnException;
import com.example.billing.payment.NotificationConflictException;
import com.example.billing.payment.NotificationNotFoundException;
import com.example.billing.payment.NotificationStateException;
import com.example.billing.payment.PaidOnBeforeMinimumException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;

/**
 * この API の例外を、すべて ProblemDetail（RFC 9457）にする。
 * Spring MVC の例外は親の {@link ResponseEntityExceptionHandler} が同じ形にする（これがあると、Spring Boot の同じ役の Bean は退く）。
 * 入力の誤りの 400 には、悪い項目の名前と決まった理由を {@code errors} に入れる。例外の文はそのまま返さない。
 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	/** 項目ごとの誤りを返す 400 の {@code detail}。Spring が検証の誤りに付ける文と同じにしてある。 */
	private static final String INVALID_CONTENT = "Invalid request content.";

	/** 値を型に変えられなかったときの理由（テーマ1で本文の JSON に決めた名前。クエリの型の誤りもこれにそろえる）。 */
	private static final String INVALID_FORMAT = "InvalidFormat";

	@ExceptionHandler({ CustomerNotFoundException.class, InvoiceNotFoundException.class,
			NotificationNotFoundException.class })
	ProblemDetail notFound(RuntimeException e) {
		log.warn("{}", e.getMessage());
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
	}

	@ExceptionHandler(OverpaymentException.class)
	ProblemDetail overpayment(OverpaymentException e) {
		log.warn("払いすぎ: invoiceId={} requested={} balance={}", e.invoiceId(), e.requested(), e.balance());
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
		problem.setProperty("balance", e.balance());
		problem.setProperty("requested", e.requested());
		return problem;
	}

	/** 拒んだ通知のお金の記録は、このログにしか残らない。決済サービス・通知の ID・請求の ID・金額を必ず出す。 */
	@ExceptionHandler(NotificationConflictException.class)
	ProblemDetail notificationConflict(NotificationConflictException e) {
		log.warn("中身の違う通知を拒みました: provider={} notificationId={} invoiceId={} amount={}", e.provider(),
				e.notificationId(), e.invoiceId(), e.amount());
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
	}

	@ExceptionHandler(NotificationStateException.class)
	ProblemDetail notificationState(NotificationStateException e) {
		log.warn("{}", e.getMessage());
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
	}

	// この下の 4 つは形が似ているが、項目の名前・返す理由の名前・
	// ログの文がそれぞれ違う。返す形は invalidContent と fieldError に
	// まとめてあり、残りは 1 つにまとめていない。

	/**
	 * 手で記録する入金の振込日が未来だった。確かめるのは入金を作るとき（{@code Payment#manual}）なので、
	 * 入力の検証（{@code @Valid}）の 400 と同じ形（項目名と決まった理由）に揃えて返す。理由の名前は Bean Validation の {@code PastOrPresent} に合わせた。
	 */
	@ExceptionHandler(FuturePaidOnException.class)
	ProblemDetail futurePaidOn(FuturePaidOnException e) {
		log.warn("未来の振込日を受けませんでした: paidOn={} receivedOn={}", e.paidOn(), e.receivedOn());
		return invalidContent(List.of(fieldError("paidOn", "PastOrPresent")));
	}

	/**
	 * 手で記録する入金の振込日が、DB の日付の型が保証する下限より前だった。確かめる場所と返す形は未来の振込日と同じ。
	 * 理由の名前は、請求の期日の上限（{@code dueDateAfterMaximum}）の {@code Max} と対にして、Bean Validation の {@code Min} に合わせた。
	 */
	@ExceptionHandler(PaidOnBeforeMinimumException.class)
	ProblemDetail paidOnBeforeMinimum(PaidOnBeforeMinimumException e) {
		log.warn("下限より前の振込日を受けませんでした: paidOn={} minimum={}", e.paidOn(), e.minimum());
		return invalidContent(List.of(fieldError("paidOn", "Min")));
	}

	/** 請求の期日が、DB の日付の型が保証する下限より前だった。返す形は振込日の下限と同じ（項目名が {@code dueDate}）。 */
	@ExceptionHandler(DueDateBeforeMinimumException.class)
	ProblemDetail dueDateBeforeMinimum(DueDateBeforeMinimumException e) {
		log.warn("下限より前の期日を受けませんでした: dueDate={} minimum={}", e.dueDate(), e.minimum());
		return invalidContent(List.of(fieldError("dueDate", "Min")));
	}

	/** 請求の期日が、DB の日付の型が保証する上限より後だった。返す形は下限と同じで、理由の名前は Bean Validation の {@code Max} に合わせた。 */
	@ExceptionHandler(DueDateAfterMaximumException.class)
	ProblemDetail dueDateAfterMaximum(DueDateAfterMaximumException e) {
		log.warn("上限より後の期日を受けませんでした: dueDate={} maximum={}", e.dueDate(), e.maximum());
		return invalidContent(List.of(fieldError("dueDate", "Max")));
	}

	/**
	 * 行のロックを待ちきれなかった（上限は application.properties の {@code innodb_lock_wait_timeout}）か、デッドロックで戻された。
	 * トランザクションは戻っていて何も記録していないので、同じ要求をそのまま送り直してよい。サーバーの不具合の 500 と分けて 503 にする。
	 * 想定内なので、スタックトレースは出さない。
	 */
	@ExceptionHandler(PessimisticLockingFailureException.class)
	ProblemDetail lockNotAcquired(PessimisticLockingFailureException e, WebRequest request) {
		log.warn("ロックを取れませんでした: {} 原因={}", request.getDescription(false),
				NestedExceptionUtils.getMostSpecificCause(e).getMessage());
		return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
				"ほかの処理と重なったため、記録せずに中止しました。もう一度送ってください");
	}

	/** 想定外の例外。ここで受け止めるとログに出なくなるので、ここで ERROR として出す。 */
	@ExceptionHandler(Exception.class)
	ProblemDetail unexpected(Exception e) {
		log.error("想定外の例外", e);
		return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "サーバーの内部で処理に失敗しました");
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ProblemDetail problem = invalidContent(ex.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(error -> fieldError(error.getField(), reasonOf(error)))
			.toList());
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	/**
	 * 本文の JSON が読めなかった。項目が分かる（型や形の誤り）なら、クエリの型の誤りと同じ形（同じ {@code detail} の文と、理由 {@code InvalidFormat}）で返す。
	 * JSON そのものが壊れていて項目が分からなければ、{@code errors} を付けずに「読めなかった」とだけ返す。
	 */
	@Override
	protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		String field = fieldOf(ex.getCause());
		ProblemDetail problem = field.isEmpty() ? ProblemDetail.forStatusAndDetail(status, "Failed to read request")
				: invalidContent(List.of(fieldError(field, INVALID_FORMAT)));
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	/**
	 * パスの値（{@code /invoices/abc} など）を型に変えられなかった。クエリ・本文の型の誤りと同じ形（同じ {@code detail} の文と、
	 * 理由 {@code InvalidFormat}）で返す。Spring の既定の {@code detail} は送られた値を含むので使わない（応答に入力をそのまま映さない）。
	 */
	@Override
	protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		String field = Objects.requireNonNullElse(ex.getPropertyName(), "");
		ProblemDetail problem = invalidContent(
				field.isEmpty() ? List.of() : List.of(fieldError(field, INVALID_FORMAT)));
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	/**
	 * 検証の誤りの理由。クエリの値を型に変えられなかったもの（Spring の {@code typeMismatch}）は、本文の JSON の型の誤りと同じ
	 * {@code InvalidFormat} にそろえる（呼ぶ側から見ると、入口が違うだけの同じ「形の誤り」）。ほかは Bean Validation の注釈の名前。
	 */
	private static String reasonOf(FieldError error) {
		if (error.isBindingFailure()) {
			return INVALID_FORMAT;
		}
		return Objects.requireNonNullElse(error.getCode(), "Invalid");
	}

	/** 項目ごとの誤り（{@code errors}）を付けた 400。{@code detail} の文は、どの入口の誤りでもこの 1 つにそろえる。 */
	private static ProblemDetail invalidContent(List<Map<String, String>> errors) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_CONTENT);
		problem.setProperty("errors", errors);
		return problem;
	}

	/** JSON の読み込みの失敗から、どの項目の話かを取り出す。取れなければ空。 */
	private static String fieldOf(Throwable cause) {
		if (!(cause instanceof JacksonException jackson)) {
			return "";
		}
		return jackson.getPath()
			.stream()
			.map(JacksonException.Reference::getPropertyName)
			.filter(Objects::nonNull)
			.collect(Collectors.joining("."));
	}

	private static Map<String, String> fieldError(String field, String reason) {
		return Map.of("field", field, "reason", reason);
	}

}

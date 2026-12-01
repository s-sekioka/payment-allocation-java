-- 入金の振込日（日本の日付）。手で記録する入金は担当者が明細の日付を入れ、決済サービスの通知から作る入金は通知を受けた日にする。
-- 今ある入金は、受け付けた時刻を日本の日付にして埋めてから NOT NULL にする。
--   手で記録した入金: 入金を受け付けた時刻（payment.received_at）
--   通知から作った入金: 通知を受けた時刻（payment_notification.received_at）。担当者が後で認めた入金も、認めた時刻ではなく通知を受けた時刻
-- 時刻は UTC で入っている（hibernate.jdbc.time_zone=UTC）。日本は夏時間が無く UTC+9 のままなので、時差の表を入れていなくても使える
-- 数値の時差で日本の時刻に直してから日付にする（UTC の 15:00 が日本の翌日 0:00）。
ALTER TABLE payment
    ADD COLUMN paid_on DATE NULL AFTER unallocated_amount;

UPDATE payment p
LEFT JOIN payment_notification n ON n.id = p.notification_id
SET p.paid_on = DATE(CONVERT_TZ(COALESCE(n.received_at, p.received_at), '+00:00', '+09:00'));

ALTER TABLE payment
    MODIFY paid_on DATE NOT NULL;

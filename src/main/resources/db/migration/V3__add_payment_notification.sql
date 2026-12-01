-- 決済サービスの通知。同じ通知を二重に計上しないよう、（決済サービス, 通知の ID）に一意制約を張る。
-- 決済サービスと通知の ID は、大文字小文字・全角半角・末尾の空白まで区別する照合順序（utf8mb4_0900_bin、NO PAD）にする。
-- 既定の utf8mb4_0900_ai_ci では、別の通知を同じ通知とみなして捨てる。utf8mb4_bin は末尾の空白を無視するので使わない。
-- 請求には外部キーを張らない。外部キーの確認で請求の行に共有ロックが掛かり、そのあと同じ取引が
-- 請求の行を書き込みのためにロックするので、同じ請求に同時に2つの通知が来ると、互いに待ってデッドロックになる。
-- 無い請求への通知も、確認待ち（PENDING）として残す。
CREATE TABLE payment_notification (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    provider        VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    notification_id VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    invoice_id      BIGINT       NOT NULL,
    amount          BIGINT       NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    applied_invoice_id BIGINT    NULL,
    received_at     DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_payment_notification UNIQUE (provider, notification_id),
    CONSTRAINT ck_payment_notification_amount CHECK (amount > 0)
);

-- 入金の、まだどの請求にも当てていない額。通知で請求残高より多く届いた分が残る。
-- 今ある入金は、消し込みの合計を引いた額で埋めてから NOT NULL にする。
ALTER TABLE payment
    ADD COLUMN unallocated_amount BIGINT NULL AFTER amount,
    ADD COLUMN notification_id    BIGINT NULL,
    ADD CONSTRAINT fk_payment_notification FOREIGN KEY (notification_id) REFERENCES payment_notification (id),
    ADD CONSTRAINT uk_payment_notification_id UNIQUE (notification_id);

UPDATE payment p
SET unallocated_amount = p.amount - COALESCE((SELECT SUM(a.amount) FROM allocation a WHERE a.payment_id = p.id), 0);

ALTER TABLE payment
    MODIFY unallocated_amount BIGINT NOT NULL,
    ADD CONSTRAINT ck_payment_unallocated CHECK (unallocated_amount >= 0 AND unallocated_amount <= amount);

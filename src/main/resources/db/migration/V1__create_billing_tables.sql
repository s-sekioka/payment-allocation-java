CREATE TABLE customer (
    id   BIGINT       NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    PRIMARY KEY (id)
);

CREATE TABLE invoice (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    customer_id BIGINT      NOT NULL,
    amount      BIGINT      NOT NULL,
    balance     BIGINT      NOT NULL,
    due_date    DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_invoice_customer FOREIGN KEY (customer_id) REFERENCES customer (id),
    CONSTRAINT ck_invoice_amount CHECK (amount > 0),
    CONSTRAINT ck_invoice_balance CHECK (balance >= 0 AND balance <= amount)
);

CREATE TABLE payment (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    amount      BIGINT      NOT NULL,
    received_at DATETIME(6) NOT NULL,
    source      VARCHAR(20) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_payment_amount CHECK (amount > 0)
);

CREATE TABLE allocation (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    payment_id BIGINT NOT NULL,
    invoice_id BIGINT NOT NULL,
    amount     BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_allocation_payment FOREIGN KEY (payment_id) REFERENCES payment (id),
    CONSTRAINT fk_allocation_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (id),
    CONSTRAINT ck_allocation_amount CHECK (amount > 0)
);

-- 監査の記録は請求に外部キーを張らない。
-- 失敗の記録は別のトランザクション（REQUIRES_NEW）で書くため、外部キーの確認で、
-- 本体のトランザクションがロックしている請求の行を待ってしまう。
CREATE TABLE audit_log (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    action      VARCHAR(50)  NOT NULL,
    target_id   BIGINT       NOT NULL,
    result      VARCHAR(10)  NOT NULL,
    reason      VARCHAR(255),
    recorded_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id)
);

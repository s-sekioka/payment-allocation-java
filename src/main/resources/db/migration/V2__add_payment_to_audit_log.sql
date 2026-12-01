-- 監査と入金を突き合わせられるように、入金の ID と金額を足す。
-- 失敗（払いすぎ）の監査では入金を戻すので、入金の ID は入らない（NULL）。金額は頼まれた額を入れる。
-- 監査の表は V1 から外部キーを持たない。ここでも張らない。
ALTER TABLE audit_log
    ADD COLUMN payment_id BIGINT NULL AFTER target_id,
    ADD COLUMN amount     BIGINT NULL AFTER payment_id;

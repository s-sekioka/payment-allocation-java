-- 一覧の検索の条件と並びに合わせた索引。
-- 並びに使う id は、InnoDB の二次索引なら書かなくても末尾に付く（主キー）。並びまで索引で賄うことを示すために、書いておく。

-- 請求を取引先で絞り、期日・ID の順に並べる（GET /invoices?customerId=...）。
-- 取引先の中を期日の順に読めるので、並べ替え（filesort）をせずに、LIMIT の件数だけ読んで止まれる。
-- 取引先の外部キーのために MySQL が作った索引（customer_id だけ）は、この索引が代わりになるので、MySQL が黙って消すことがある（このリポジトリで消えたかは確かめていない）。
CREATE INDEX ix_invoice_customer_due ON invoice (customer_id, due_date, id);

-- 請求を状態（と期日の範囲）で絞る（GET /invoices?status=UNPAID&status=PARTIALLY_PAID&dueTo=...）。
-- 入金済みが多くなる表で、未入金・一部入金の請求だけを期日の範囲で拾う（期日を過ぎた請求の一覧も同じ形になる）。
-- 状態を複数指定すると、状態ごとの範囲を合わせるので並べ替えは残る（並べ替えるのは当たった行だけ）。
CREATE INDEX ix_invoice_status_due ON invoice (status, due_date, id);

-- 条件を省いた一覧と、期日の範囲だけで絞る検索（GET /invoices、GET /invoices?dueFrom=...&dueTo=...）。
-- 期日・ID の順に読み、LIMIT の件数で止まれる。期日と ID は請求を作った後に変わらないので、入金で請求を更新しても、この索引は書き換わらない。
CREATE INDEX ix_invoice_due ON invoice (due_date, id);

-- 確認待ちの通知の一覧（GET /payment-notifications?status=PENDING）。状態で絞り、ID の順に読む。
CREATE INDEX ix_payment_notification_status ON payment_notification (status, id);

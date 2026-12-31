-- 残高があるか（balance > 0）の列と、延滞の一覧（GET /invoices/overdue）と、
-- 残高のある請求の検索（GET /invoices?status=UNPAID,PARTIALLY_PAID）のための索引。
-- 状態（未入金・一部入金）の IN で絞ると、MySQL は ix_invoice_due を期日の古い順に読むことがあり、古い入金済みの請求を全部読み飛ばしてから
-- 1 ページ分を見つける（請求 100 万件で約 87 万行、API の応答で約 1.3 秒）。等しいで比べる 1 つの列にすれば、残高のある請求だけを期日の順に読み、
-- 並べ替えずに LIMIT の件数で止まれる。
-- 値は残高から MySQL が計算するので、残高と食い違わない。VIRTUAL なので、表には値を持たず、索引にだけ入る。
ALTER TABLE invoice
    ADD COLUMN has_balance BOOLEAN GENERATED ALWAYS AS (balance > 0) VIRTUAL NOT NULL;

CREATE INDEX ix_invoice_has_balance_due ON invoice (has_balance, due_date, id);

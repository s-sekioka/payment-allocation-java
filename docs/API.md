# API

用語（請求残高・消し込みなど）の説明は、[README](../README.md) の「用語」にあります。

## 試し方

README の「動かし方」のとおりに起動すると、`http://localhost:8080` で受け付けます。JSON を送るときは `Content-Type: application/json` を付けます。一覧の `page` は 0 から数え、`size` は既定 20・上限 100 です（101 以上は 400）。

取引先 → 請求 → 入金 → 請求を読む、の順に試せます（ID は、前の応答で返った値を使います。下の例は空の DB から始めたとき）。

```bash
# 取引先を作る → 201 {"id":1,"name":"株式会社テスト"}
curl -X POST http://localhost:8080/customers -H 'Content-Type: application/json' -d '{"name": "株式会社テスト"}'

# 請求を作る（期日を過去にすると、延滞の一覧に出る）→ 201 {"id":1,...,"balance":10000,"status":"UNPAID"}
curl -X POST http://localhost:8080/invoices -H 'Content-Type: application/json' -d '{"customerId": 1, "amount": 10000, "dueDate": "2026-11-30"}'

# 手入力の入金を記録する → 201 {"paymentId":1,"invoiceId":1,"amount":3000,...,"invoiceBalance":7000,"invoiceStatus":"PARTIALLY_PAID"}
curl -X POST http://localhost:8080/invoices/1/payments -H 'Content-Type: application/json' -d '{"amount": 3000, "paidOn": "2026-12-01"}'

# 請求を読む（入金の内訳つき）→ 200 {"id":1,...,"balance":7000,"allocations":[{"paymentId":1,"amount":3000,...,"source":"MANUAL"}]}
curl http://localhost:8080/invoices/1

# 請求残高を超えて入金する → 409（入金は記録されない）{"detail":"請求 1 の残高 7000 円を超えて 99999 円は当てられません",...}
curl -X POST http://localhost:8080/invoices/1/payments -H 'Content-Type: application/json' -d '{"amount": 99999, "paidOn": "2026-12-01"}'

# 決済サービスの通知を送る → 201。同じものをもう一度送ると 200 で "duplicate":true（入金は 1 件のまま）
curl -X POST http://localhost:8080/payment-notifications -H 'Content-Type: application/json' -d '{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": 1, "amount": 3000}'

# 無い請求あての通知 → 202 で確認待ち。確認待ちの一覧に出る
curl -X POST http://localhost:8080/payment-notifications -H 'Content-Type: application/json' -d '{"provider": "example-pay", "notificationId": "evt_2", "invoiceId": 999, "amount": 3000}'
curl 'http://localhost:8080/payment-notifications?status=PENDING'
```

- `paidOn`（振込日）は未来の日付を受けないので、例の日付は試す日に合わせて変えてください。
- Windows の PowerShell やコマンドプロンプトから日本語を含む JSON を送ると、文字が UTF-8 にならずに 400（`InvalidFormat`）になることがあります。JSON を UTF-8 のファイルに書いて `--data-binary @ファイル名` で送るか、Postman などの道具を使ってください。
- 手入力の入金は冪等ではないので、同じ入金を 2 回送ると 2 件になります（決済サービスの通知は、同じ通知の ID なら 1 件）。

## 一覧

| メソッド | パス | すること |
|---|---|---|
| POST | `/customers` | 取引先を作る（`{"name": "株式会社テスト"}`） |
| POST | `/invoices` | 請求を作る（`{"customerId": 1, "amount": 10000, "dueDate": "2026-11-30"}`。`dueDate` は過去の日付も受けるが、1000-01-01 より前と 9999-12-31 より後は 400。時刻つき（`2026-11-30T00:00:00Z` など）も 400） |
| GET | `/invoices` | 請求を探す（`customerId`・`status`（複数可）・`dueFrom`・`dueTo`、`page`・`size`）。入金の内訳（当てた額・振込日など）と一緒に、期日の古い順に返す。`dueFrom` が `dueTo` より後なら 400。`dueFrom`・`dueTo` は 1000-01-01 より前と 9999-12-31 より後も 400 |
| GET | `/invoices/overdue` | 期日を過ぎても残高のある請求の一覧（期日の翌日から、日本の日付で数える。何日過ぎたかを含む。`customerId` で取引先を絞れる。`page`・`size`） |
| GET | `/invoices/{id}` | 請求を読む（請求残高と状態、入金の内訳を含む。検索の 1 件と同じ形） |
| POST | `/invoices/{id}/payments` | 入金を記録して請求に当てる（`{"amount": 3000, "paidOn": "2026-11-02"}`。`paidOn` は銀行の明細の振込日で必須、範囲は 1000-01-01 から受け付けた日まで。未来の日付・1000-01-01 より前・時刻つきは 400） |
| POST | `/payment-notifications` | 決済サービスの入金の通知を受ける（`{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": 1, "amount": 3000}`）。入金にしたら 201、請求が無ければ入金にせず確認待ちで 202、同じ通知の 2 回目は前の結果（確認待ちなら 202、それ以外は 200）、同じ通知の ID で中身が違えば 409。決済サービスの名前と通知の ID は、英数字と `_` `-` `.` `:` だけ（大文字小文字は区別する） |
| GET | `/payment-notifications?status=PENDING` | 確認待ちの通知の一覧（担当者が使う。`page`・`size`） |
| POST | `/payment-notifications/{id}/accept` | 確認待ちの通知を、選んだ請求で入金にする（`{"invoiceId": 1}`）。同じ請求で 2 回認めても入金は 1 件 |
| POST | `/payment-notifications/{id}/reject` | 確認待ちの通知を、本物の入金ではないとして退ける（お金は動かない） |

決済の通知の API（受ける・認める・退ける）の応答の `paymentId`・`allocatedAmount`（当てた額）・`unallocatedAmount`（まだ当てていない額）は、入金にした通知だけが持ち、`amount = allocatedAmount + unallocatedAmount` です。入金にしていない通知（確認待ち・退けた）では、3 つとも null です（項目はあります）。

失敗は ProblemDetail（`application/problem+json`）で返します。入力の誤りの 400 には、項目が分かるときは、悪い項目の名前と理由（`errors`）が入ります。

同じ請求や通知への処理が重なり、行のロックを 5 秒待っても順番が来なかったとき（または、互いに待ち合って DB に戻されたとき）は 503 です。何も記録していないので、同じ要求をそのまま送り直せます。

一覧（`GET /invoices`・`GET /invoices/overdue`・確認待ちの通知の一覧）について:

- 知らない指定（`sort` や打ち間違えた名前）は、誤りにせず無視します。`status` は 2 回送るとどちらも効きます（複数の指定）。ほかの指定は、同じものを 2 回送ると 1 回目だけが効きます。並びは変えられません（請求は期日の古い順・同じなら ID の順、確認待ちの通知は ID の順）。
- ページは件数で読み飛ばして区切ります。一覧を 1 ページずつ見ている間に、入金で残高が 0 になった請求や、認めた・退けた通知のように、一覧から外れるものがあると、次のページで 1 件飛ばすことがあります。一覧を見ながら入金を記録したら、0 ページ目から見直してください。

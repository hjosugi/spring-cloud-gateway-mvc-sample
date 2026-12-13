# client

gateway がメッセージを変えていないことを確かめる JMeter クライアントです。

[old-vs-new.jmx](old-vs-new.jmx) には 28 のリクエストがあります。JSON とフォームのログイン、ユーザー登録、取得、変更、削除、クエリとヘッダーのエコー、バイナリ、gzip、304、リダイレクト、Cookie、繰り返しヘッダー、chunked と大きなレスポンス、各種エラーです。[run.sh](run.sh) はこの計画を 2 回流します。

| 回 | 宛先 | プロパティ | `additional` |
| --- | --- | --- | --- |
| old | sample-api | [old.properties](old.properties) | なし |
| new | gateway | [new.properties](new.properties) | JSON 本文すべてに英数字 10 文字のランダム値。末尾、先頭、途中の 3 通りの位置に入れる |

各リクエストは `X-Capture-Id: <実行 ID>-<ラベル>` を付けるので、sample-api は旧と新のリクエストを同じ ID で記録します。そのうえで [compare.py](compare.py) がリクエストごとに次を確かめます。

1. 新クライアントの本文は、旧クライアントの本文に `additional` を足しただけであること
2. sample-api が 2 回とも同じリクエストを受け取ったこと（リクエスト行、ヘッダー行、本文の SHA-256）
3. クライアントが 2 回とも同じレスポンスを受け取ったこと（ステータス行、ヘッダー行、本文のバイト列）。`Date`、`Connection`、`Keep-Alive` は除く

結果はリクエストごとに JSON 1 行で出力し、1 件でも違えば終了コードが 0 以外になります。

`make compare`（Compose）か `make client`（ECS タスク）で実行します。JMeter の GUI で開くときは、プロパティ `target_host`、`target_port`、`run_id` を渡してください。

```sh
jmeter -t old-vs-new.jmx -q new.properties -Jtarget_host=localhost -Jtarget_port=18090 -Jrun_id=gui
```

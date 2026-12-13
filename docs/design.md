# 設計メモ

gateway が守る約束は 1 つです。クライアントと sample-api の間でやり取りされるメッセージを変えないこと。例外は、新しいクライアントが足す `additional` を取り除くことだけです。以下はその約束を守るために何をしたか、何がまだ守れないかの記録です。

## 1. Spring Cloud Gateway の標準プロキシを使わない理由

ルーティングには Spring Cloud Gateway Server WebMVC の `GatewayRouterFunctions` を使いますが、上流への転送は標準の `HandlerFunctions.http()`（`ProxyExchangeHandlerFunction` と `RestClientProxyExchange`）ではなく、[TransparentProxyHandler](../gateway/src/main/java/io/github/hjosugi/gateway/proxy/TransparentProxyHandler.java) で行います。標準の経路は次のようにメッセージを変えるためです（5.1.0 のソースで確認）。

| 標準の経路でおきること | 場所 |
| --- | --- |
| クエリ文字列をいったん分解してエンコードし直す（`a+b` と `a%20b` の区別、`%2F` などが変わりうる） | `ProxyExchangeHandlerFunction#handle` の `MvcUtils.encodeQueryParams` |
| `Content-Length` を外し、本文を chunked で送り直す | `RemoveContentLengthRequestHeadersFilter` |
| クライアントが付けた `X-Forwarded-*` と `Forwarded` を消す | `RemoveXForwardedRequestHeadersFilter`、`RemoveForwardedRequestHeadersFilter` |
| フォーム本文をパラメータから組み立て直す | `FormFilter`（`form-filter.enabled: false` で無効化） |
| レスポンスヘッダーを `HttpHeaders`（名前ごとのマップ）に詰め替える。異なる名前の行の並び順と、同名の 2 行目以降の綴りが失われる | `ProxyExchangeHandlerFunction`、`GatewayServerResponse` |
| `GET` と `HEAD` で ETag と Last-Modified を自分で評価し、上流の 200 を 304 に変えることがある。このとき本文を書く処理が呼ばれず、上流の接続が閉じられない | `AbstractGatewayServerResponse#writeTo` |

## 2. 変えないための仕組み

### リクエスト

- **リクエストターゲット**: サーブレットコンテナが受け取ったパスとクエリの文字列をそのまま上流のリクエスト行に使います（デコードもエンコードもしない）。
- **ヘッダー行**: Tomcat 内部のヘッダー一覧（`MimeHeaders`）を 1 行ずつ到着順に読み、同じ順序と綴りで送ります（[TomcatMessages](../gateway/src/main/java/io/github/hjosugi/gateway/proxy/TomcatMessages.java)、[OutgoingRequest](../gateway/src/main/java/io/github/hjosugi/gateway/proxy/OutgoingRequest.java)）。サーブレット API は名前ごとにまとめて返すため、順序と綴りが失われます。
- **接続ごとの行**: `Host`、`Connection`、`Content-Length`、`Transfer-Encoding` はこの区間の値を入れますが、位置と綴りはクライアントのものを使います。その他の接続ごとの行（`Keep-Alive`、`TE`、`Connection` で名指しされた行など）は転送しません（RFC 9110 7.6.1）。
- **本文**: `additional` を探す必要がある JSON（既定は `application/json` と `application/*+json`）だけをメモリに読みます。それ以外は Tomcat の入力ストリームをそのまま上流の接続に流します。chunked で来たものは chunked で、Content-Length 付きで来たものは同じ長さで送ります。
- **HTTP クライアント**: Apache HttpClient 5 から、自分の判断でメッセージを変える機能をすべて外しています。既定の User-Agent、Accept-Encoding の付与と自動展開、Cookie の管理、リダイレクトの追跡、再送、プロトコルのアップグレードです。
- **Expect: 100-continue**: Tomcat はヘッダーを受け取った時点で 100 Continue を返すため、`continueResponseTiming=onRead` にして、本文を実際に読むとき（上流が本文を求めたとき）まで返事を遅らせます。

### レスポンス

- `ServerResponse` を自前で実装し（[UpstreamResponse](../gateway/src/main/java/io/github/hjosugi/gateway/proxy/UpstreamResponse.java)）、上流のヘッダー行を到着順のまま Tomcat のヘッダー一覧に書きます。`Content-Type` もパースせずにそのまま書きます（サーブレット API を通すと `text/plain; charset=utf-8` が `text/plain;charset=utf-8` に変わる）。
- 本文は届いた分から順に書き、最後に flush してからコンテナに渡します。上流が chunked なら chunked、Content-Length 付きならその長さのまま出ます。
- ステータスは上流のものをそのまま返します。304 への書き換えはしません。

### CORS

Spring MVC は CORS のプリフライト（`OPTIONS` と `Origin` と `Access-Control-Request-Method`）をハンドラーの手前で自分で返します。CORS の判断は sample-api のものなので、gateway の `RouterFunctionMapping` ではプリフライトも普通のリクエストとして転送します。

## 3. `additional` の除去

[JsonMemberRemover](../gateway/src/main/java/io/github/hjosugi/gateway/json/JsonMemberRemover.java) が JSON をバイト位置だけ調べ、ルートオブジェクトの `additional` メンバーを、そのメンバーだけが必要としていた区切り（カンマと空白）ごと切り取ります。JSON をオブジェクトに読み込んで書き直すと、空白、数値の書き方（`1.0`、`1E+3`、`-0`）、エスケープ（`あ`、`\/`）、重複キーが変わるためです。ネストしたオブジェクトの中の同名メンバー、壊れた JSON、ルートが配列の JSON には手を付けません。

除去は JSON の本文だけが対象です。フォームやクエリに `additional` が付いていてもそのまま転送します。新しいクライアントは JSON 本文にだけ付ける、という取り決めです。

## 4. ログ

### 4 点ログ（マスクあり）

| 点 | 何をいつ書くか |
| --- | --- |
| 1 client → gateway | 受け取ったリクエスト。本文を読み終えた時点 |
| 2 gateway → sample-api | 上流に送ったリクエスト。HTTP クライアントが接続用の行を決めた後の、実際に送ったヘッダー |
| 3 sample-api → gateway | 上流のレスポンス。本文を最後まで読んだ時点 |
| 4 gateway → client | クライアントに返したレスポンス。Tomcat が足した行も含む |

マスクは [SecretMasker](../gateway/src/main/java/io/github/hjosugi/gateway/logging/SecretMasker.java) で、ログ用のコピーにだけ行います。

- 対象は `GATEWAY_MASK_KEYS`（既定 `password`）の値です。JSON の全階層、フォーム本文、クエリ文字列、同名のヘッダーに効きます。`Authorization`、`Cookie`、`Set-Cookie` などは `GATEWAY_MASK_HEADERS` で値ごと隠します（Basic 認証の値はパスワードの Base64 です）。
- **マスクしてから切り詰めます**。ログの本文は既定 1MB までですが、先に切ると JSON として読めなくなり、パスワードが素通りしうるためです。ストリームで流した本文のように、最初から途中までしかない場合は、読めたところまでの JSON メンバーと、残りのパターン照合の両方で隠します。
- `Content-Encoding: gzip` と `deflate` は展開してから隠します。展開できない符号化（`br` など）の本文はログに書きません。
- 文字列として読めない本文も、Base64 にする前にバイト列のまま検索して隠します。

### wiretap（マスクなし）

Spring Cloud Gateway を WebFlux で動かすと Reactor Netty の wiretap が使えますが、サーブレットのスタックにはありません。そこで gateway の 2 つのソケットを直接見ます。パスワードがそのまま残るため、`GATEWAY_WIRETAP_ENABLED=true` を指定したときだけ有効になります。

- クライアント側: Tomcat の `NioChannel` を差し替え、ソケットから読んだバイトと書いたバイトを記録します（[WiretapNioChannel](../gateway/src/main/java/io/github/hjosugi/gateway/wiretap/WiretapNioChannel.java)）。管理ポート（8081）は対象外です。
- sample-api 側: HttpClient のソケットを差し替えます（[WiretapSocket](../gateway/src/main/java/io/github/hjosugi/gateway/wiretap/WiretapSocket.java)）。

1 回の読み書きが 1 イベントです。`wiretap_seq` は単調増加の連番で、同じ時刻のイベントでも順序を戻せます。

### FireLens

[infra/log-router/extra.conf](../infra/log-router/extra.conf) の流れです。

1. Docker が 16KB で分割した行を `multiline`（`partial_message`）でつなぎ直す
2. JSON として読み、`level` などをレコードの項目にする（JSON でない行は `log` のまま残る）
3. `level` が ERROR か FATAL、または stderr の行を `rewrite_tag` で `error.<コンテナ名>` に複製する（元のレコードも残す）
4. 元のレコードはすべて S3 へ、複製は CloudWatch Logs のエラー用ロググループへ

アプリは起動バナーを出さず（`spring.main.banner-mode: off`）、標準出力は JSON だけにしています。ログルーター自身のログは別のロググループに、エラーだけを出します。S3 と CloudWatch Logs へ書く権限はタスクロールにあります。

ログは長く持ちません。S3 のバケットは 1 日で失効させ、CloudWatch Logs の 2 つのロググループの保持期間は 1 日（選べる最短）です。

## 5. AWS の構成

- ECS の EC2 起動タイプ。インスタンスは Amazon Linux 2023 の ECS 最適化 AMI（公開 SSM パラメータから取得）
- ネットワークモードは `bridge` です。2 つのタスクが 1 台の EC2 インスタンスで動き、sample-api は 8080 番、gateway は 8081 番ポートとしてインスタンスに公開されます。間にロードバランサーは置きません（ロードバランサーがヘッダーを足すため）
- gateway は `host.docker.internal:8080` で sample-api に接続します。これは gateway 自身が動くインスタンスを指し、そこに公開された sample-api に届きます。そのため 2 つのサービスは同じインスタンスにいる必要があり、インスタンスは 1 台です
- 旧新比較のクライアントは ECS に載せず、手元のマシンからインスタンスの公開 IP の 8080 番と 8081 番に接続します。接続できるアドレスの範囲は `InboundCidr` で絞れます
- gateway は `Host` に sample-api への宛先の名前（`host.docker.internal:8080`）を入れ、sample-api の echo の応答にそれが現れます。そのため比較の旧側も同じ名前で sample-api を呼びます。クライアントのコンテナの中でその名前をインスタンスのアドレスに解決させています
- タスクはインスタンスのネットワークを使うため、VPC エンドポイントは S3 のゲートウェイエンドポイント（無料）だけです
- ポートは固定のため、ローリング更新のあいだに新旧のタスクを並べて起動できません。`MinimumHealthyPercent` は 0 で、更新されるサービスは一度止まります
- wiretap（`GatewayWiretapEnabled`）と request capture（`SampleApiCaptureEnabled`）は既定で無効です。どちらもマスクしないためです。capture が有効なときだけ、capture トークンが sample-api に渡ります。トークンはデプロイスクリプトが毎回引き直すランダムな値で、Secrets Manager は使いません（タスク定義に平文で入るため、秘密ではない）
- ログの保持は短くしてあります。S3 のバケットは 1 日で失効し、CloudWatch Logs の 2 つのロググループの保持期間は 1 日です

## 6. 旧新一致の確かめ方

| 層 | 何を比べるか | どこで |
| --- | --- | --- |
| ソケット | 上流が受け取ったバイト列（chunked 以外）、クライアントが受け取ったステータス行・全ヘッダー行・本文 | [GatewayTransparencyTest](../gateway/src/test/java/io/github/hjosugi/gateway/GatewayTransparencyTest.java)（83 ケース） |
| ログ | 4 点ログのマスク、wiretap がワイヤーのバイト列を再現すること | [GatewayLogTest](../gateway/src/test/java/io/github/hjosugi/gateway/GatewayLogTest.java) |
| 実 API | JMeter の 28 リクエストで、クライアント側の差が `additional` だけであること、sample-api が受け取ったリクエスト（行、ヘッダー、本文の SHA-256）、クライアントが受け取ったレスポンス（ステータス行、ヘッダー、本文の SHA-256） | [client/compare.py](../client/compare.py) |
| ECS | デプロイした sample-api と gateway に対し、手元から同じ比較を実行し、FireLens の出力（S3 に全ログ、CloudWatch Logs にエラーのみ）を確認 | [infra/scripts/run-client.sh](../infra/scripts/run-client.sh)、[infra/scripts/verify-logs.sh](../infra/scripts/verify-logs.sh) |

JMeter の比較では `Date`（応答した時刻）と、`Connection`、`Keep-Alive`（各クライアントの接続のこと）を除きます。

## 7. 既知の制約

- **ヘッダー値の前後の空白**: `X-Empty:` は `X-Empty: ` として届きます。値の前後の空白は値に含まれない（RFC 9110 5.5）ため、Tomcat も HttpClient も正規化します。テストはこの空白だけを揃えてからバイト列を比べます。
- **chunk の切れ目**: chunked の本文は中身が同じでも、chunk の大きさは区間ごとに変わります。
- **HTTP/1.1 のみ**: クライアント側の HTTP/2 と、上流への TLS の wiretap は対象外です。TLS のソケットは暗号文なので、wiretap は平文の接続だけを記録します。
- **JSON 本文の上限**: `additional` を探すため、JSON 本文は既定 10MB までメモリに読みます。超えると 413 を返します（`GATEWAY_ADDITIONAL_MAX_BODY_SIZE`）。
- **ステータス行の理由句**: Tomcat は理由句を書かないため、上流が `200 OK` と書いても `200 ` で返ります。

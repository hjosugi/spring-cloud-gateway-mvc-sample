# spring-cloud-gateway-mvc-sample

既存の API（`sample-api`）とクライアントの間に Spring Cloud Gateway Server WebMVC を入れ、リクエストとレスポンスを一切変えずに、すべてをログに残すサンプルです。

- クライアントから gateway、gateway から sample-api、sample-api から gateway、gateway からクライアントの 4 点で、リクエストとレスポンスをログに出します。`password` の値はマスクします。
- 同じ 4 点で wiretap ログ（ソケットを通ったバイト列そのもの）も出します。こちらはマスクしません。
- 新しいクライアントは JSON ボディに `additional`（英数字 10 文字のランダム値）を足します。gateway はこの項目だけを取り除いてから sample-api に渡します。
- gateway を入れる前（クライアント → sample-api）と後（クライアント → gateway → sample-api）で、`additional` 以外のリクエストとレスポンスが同じであることを JMeter とテストで確かめます。
- ECS（EC2 起動タイプ、Amazon Linux 2023）にサービスとして載せ、FireLens で全ログを S3 に、エラーログだけを CloudWatch Logs に送ります。ローカルでは AWS エミュレーター [Floci](https://github.com/floci-io/floci) に同じテンプレートをデプロイできます。

| 項目 | 内容 |
| --- | --- |
| 言語・実行環境 | Java 17（Amazon Corretto 17） |
| フレームワーク | Spring Boot 4.2.0、Spring Cloud 2026.0.0（Spring Cloud Gateway Server WebMVC 5.1.0） |
| Web スタック | サーブレット（Tomcat 11）のみ。WebFlux と Reactor Netty は Maven Enforcer でビルドを失敗させて禁止 |
| クライアント | Apache JMeter 5.6.3 |
| コンテナ | Amazon Linux 2023 ベース。ログルーターは AWS for Fluent Bit 3.5.12 |
| インフラ | CloudFormation（ECS on EC2、ECS 最適化 AMI は Amazon Linux 2023） |

設計の判断と既知の制約は [docs/design.md](docs/design.md) にまとめています。

## 構成

```
JMeter ──(old)──────────────────────────────▶ sample-api
JMeter ──(new, +additional)──▶ gateway ──────▶ sample-api
                                 │ 4 点ログ（マスクあり）
                                 │ wiretap（マスクなし）
                                 ▼
                     stdout (JSON 1 行 1 イベント)
                                 │ FireLens (Fluent Bit)
                     ┌───────────┴───────────┐
                     ▼                       ▼
             S3: 全ログ            CloudWatch Logs: ERROR のみ
```

| ディレクトリ | 内容 |
| --- | --- |
| [sample-api/](sample-api/) | 既存 API の見本。状態を持たず、同じリクエストには同じレスポンスを返す。比較用にリクエストを記録する機能（既定は無効、トークン必須）を持つ |
| [gateway/](gateway/) | Spring Cloud Gateway Server WebMVC。透過プロキシ、`additional` の除去、4 点ログ、wiretap |
| [client/](client/) | JMeter のテスト計画、旧新比較スクリプト、クライアント用イメージ |
| [infra/](infra/) | CloudFormation、FireLens 設定、デプロイ・検証スクリプト |

## 必要なもの

- **JDK 17**。コンパイルもテストも Maven Toolchains で JDK 17 に統一しています（pom.xml の `maven-toolchains-plugin`）。Maven 自体はどの JDK で動いても構いません
  - mise を使う場合: リポジトリの [mise.toml](mise.toml) が JDK 17 を固定しています。`mise install` のあと、次のような `~/.m2/toolchains.xml` を用意してください

    ```xml
    <toolchains>
      <toolchain>
        <type>jdk</type>
        <provides><version>17</version></provides>
        <configuration><jdkHome>/home/YOU/.local/jdks/temurin-17</jdkHome></configuration>
      </toolchain>
    </toolchains>
    ```

  - CI では setup-java が入れた Corretto 17 を [.github/toolchains.xml](.github/toolchains.xml) から登録します
- Podman または Docker（Compose は `podman-compose` か `docker compose`）。コンテナイメージも Corretto 17 です
- AWS CLI v2、`jq`、Python 3
- VS Code を使う場合は、開いたときに推奨拡張機能（Java、Spring Boot、YAML、XML、コンテナ、AWS Toolkit）が提案されます。起動構成は `.vscode/launch.json`、言語サーバーが使う JDK は `.vscode/settings.json` の `java.configuration.runtimes` で JDK 17 に向けています

## 設定

環境ごとに変わる値は環境変数で渡します。アプリの設定は各モジュールの `application.yaml` に集め、`${NAME:既定値}` の形で環境変数から上書きできるようにしています。

```sh
cp .env.example .env   # .env は git の対象外
```

主な値は [.env.example](.env.example) を見てください。アカウント ID やトークンをリポジトリに書く必要はありません。ECS 上の capture トークンは Secrets Manager が生成します。

マスクしないログは 2 つあり、どちらも既定で無効です。

| 設定 | 何をするか | 既定 |
| --- | --- | --- |
| `GATEWAY_WIRETAP_ENABLED` | gateway の wiretap。ソケットを通ったバイト列をマスクせずにログへ書く | `false` |
| `SAMPLE_API_CAPTURE_ENABLED` | sample-api の request capture。受け取ったリクエスト行とヘッダーをメモリに保持する | `false` |

旧新比較は両方を使うので、比較をするときは `.env` で `true` にするか、make のコマンドラインで渡します（`.env` より優先されます）。

```sh
make deploy client verify GATEWAY_WIRETAP_ENABLED=true SAMPLE_API_CAPTURE_ENABLED=true
```

`SAMPLE_API_CAPTURE_ENABLED=false` のときは、JMeter のクライアント用タスク定義と Secrets Manager の capture トークンは作られません。

## 使い方

### テスト

```sh
make test
```

165 件のテストが走ります。中心は [GatewayTransparencyTest](gateway/src/test/java/io/github/hjosugi/gateway/GatewayTransparencyTest.java) で、同じリクエストを生ソケットで上流へ直接送った場合と gateway 経由で送った場合を比べ、上流が受け取ったバイト列とクライアントが受け取ったレスポンスが一致することを確かめます。クエリの再エンコード、ヘッダーの順序と大文字小文字、`Content-Type` のパラメータの書き方、chunked と Content-Length の使い分け、gzip、304、HEAD、CORS プリフライトなどを含みます。

テストクラスは互いに並行で走ります（JUnit の並列実行、クラス単位。標準出力を捕まえる [GatewayLogTest](gateway/src/test/java/io/github/hjosugi/gateway/GatewayLogTest.java) だけは `@Isolated` で単独）。また、`verify` の最初で Spotless が未使用 import を取り除き、コードを整形してからコンパイルします。整形だけを先に掛けるには `make format` を、コミット済みソースの検査には `./mvnw spotless:check` を使います。

### ローカルで旧新比較（AWS なし）

```sh
make compare
```

sample-api、gateway、JMeter を Compose で起動し、旧クライアント（sample-api へ直接）と新クライアント（gateway 経由、`additional` 付き）を同じテスト計画で 1 回ずつ流して比べます。最後に `old/new comparison: 28 of 28 requests identical` と出れば一致です。

### ローカルの AWS エミュレーターへデプロイ

```sh
make emulator-up   # Floci を起動（http://localhost:4566）
make deploy GATEWAY_WIRETAP_ENABLED=true SAMPLE_API_CAPTURE_ENABLED=true   # イメージを作って ECR に push し、CloudFormation をデプロイ
make client        # JMeter を ECS タスクとして 1 回実行
make verify        # S3 の全ログと CloudWatch Logs のエラーログを検査
make destroy       # スタックを削除
make emulator-down # エミュレーターを削除
```

`make deploy` に何も渡さなければ wiretap と request capture は無効のままデプロイされます。そのとき `make client` はクライアント用のタスクがないため終了コード 2 で止まります。

FireLens はアプリのコンテナのログを Docker の fluentd ログドライバーでログルーターに渡します。Podman にはこのドライバーがないため、エミュレーターは Docker エンジン（`docker:dind`）の中で Floci を動かします。Docker のホストでも同じ手順で動きます。

### AWS へデプロイ

```sh
aws login                       # または AWS_PROFILE に SSO などのプロファイル名
sed -i 's/^TARGET=.*/TARGET=aws/' .env
make deploy                     # wiretap と request capture は無効のままデプロイ
make deploy client verify \    # 旧新比較とログを検証するときは両方を有効にしてデプロイし直す
    GATEWAY_WIRETAP_ENABLED=true SAMPLE_API_CAPTURE_ENABLED=true
make deploy                     # 検証が済んだら両方を無効に戻す
make destroy                    # 終わったら削除
```

### 費用

既定の構成がこの構成の最小です。t3.small 2 台と、CloudWatch Logs のインターフェイス VPC エンドポイント 1 つが主な費用です。

- **EC2 は t3.small 2 台が最小です**。タスクごとに ENI を 1 つ使い、t3.small 1 台にはタスクが 2 つまでしか入らないためです。1 台だと 2 つのサービスは収まっても、ローリング更新の途中でタスクが 3 つ必要になり、更新が止まります
- **Secrets Manager のシークレットと JMeter のクライアント用タスクは、request capture を有効にしたときだけ作られます**。既定では作られません
- **ログは最大 1 日で消えます**。S3 の全ログバケットと、CloudWatch Logs のロググループ 2 つ（エラー用と、ログルーター自身の出力用）が対象です。CloudWatch Logs には 2 日という選択肢がないため、両方とも 1 日にしています

使わないときは `make destroy` で消すのが一番安くなります。

## CI / CD

main への push ごとに GitHub Actions が次を行います（[.github/workflows/ci.yml](.github/workflows/ci.yml)）。

| ジョブ | 内容 |
| --- | --- |
| Maven verify (Java 17) | Spotless の検査、全テスト |
| CloudFormation lint | cfn-lint |
| Old/new comparison with JMeter | Compose で起動し、28 リクエストの旧新比較 |
| GitHub Release (exec jars) | 上の 3 つが通った後、実行可能 jar を添付した GitHub Release を作成（タグ `v<pom バージョン>`、常に main の最新に付け替え） |

## 検証結果（2026-12-13、ローカルの AWS エミュレーター）

`make emulator-up deploy client verify GATEWAY_WIRETAP_ENABLED=true SAMPLE_API_CAPTURE_ENABLED=true` の結果です。ECS（EC2 起動タイプ、Amazon Linux 2023 の ECS 最適化 AMI）に sample-api と gateway をサービスとして載せ、JMeter を ECS タスクとして流しました。

| 確認 | 結果 |
| --- | --- |
| 旧（sample-api へ直接）と新（gateway 経由、`additional` 付き）の比較 | 28 件中 28 件一致 |
| 4 点ログ | 28 件のやり取りすべてで 4 点がそろう。112 イベントに平文のパスワードなし |
| `additional` | 1 点目（client → gateway）で 8 件、2 点目（gateway → sample-api）で 0 件 |
| wiretap | 4 点すべてあり。平文のパスワードを含む（マスクしない） |
| S3（FireLens の全ログ） | INFO、WARN、ERROR、JSON でない行のすべて |
| CloudWatch Logs（エラー用） | 4 イベント、すべて ERROR |

AWS の実アカウントへのデプロイは同じテンプレートとスクリプトで行えますが、まだ実行していません（[#1](https://github.com/hjosugi/spring-cloud-gateway-mvc-sample/issues/1)）。

## ログの形

gateway は標準出力に JSON を 1 行 1 イベントで書きます（Spring Boot の structured logging、logstash 形式）。

4 点ログ（`logger_name: gateway.exchange`）の例です。1 つのやり取りの 4 イベントは同じ `exchange_id` を持ちます。

```json
{"message":"[1/4 client->gateway] POST /api/login","point":"client_to_gateway","exchange_id":"…","headers":["Content-Type: application/json","Authorization: Basic ****"],"body":"{\"username\":\"alice\",\"password\":\"****\",\"additional\":\"ficce3XBYm\"}"}
{"message":"[2/4 gateway->sample-api] POST /api/login","point":"gateway_to_sample_api","exchange_id":"…","body":"{\"username\":\"alice\",\"password\":\"****\"}"}
```

wiretap（`logger_name: gateway.wiretap`）は 1 回のソケットの読み書きごとに 1 イベントで、`wiretap_data` にバイト列をそのまま（UTF-8 として読めなければ Base64 で）入れます。`wiretap_seq` で順序を復元できます。wiretap はパスワードを平文で含むため、既定で無効です。`GATEWAY_WIRETAP_ENABLED=true` にするのはテスト環境だけにしてください。

## ライセンス

[Apache License 2.0](LICENSE)

# RecordOnDeath

[English](README.md) | 日本語

[![Build and tests](https://img.shields.io/github/actions/workflow/status/jukey17/RecordOnDeath/release.yml?branch=main&label=build%20%26%20tests)](https://github.com/jukey17/RecordOnDeath/actions/workflows/release.yml?query=branch%3Amain)
[![Release](https://img.shields.io/github/v/release/jukey17/RecordOnDeath?label=release)](https://github.com/jukey17/RecordOnDeath/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/jukey17/RecordOnDeath/total)](https://github.com/jukey17/RecordOnDeath/releases)
[![Paper 26.4.1](https://img.shields.io/badge/Paper-26.4.1-blue)](https://papermc.io/downloads/paper)
[![Java 25](https://img.shields.io/badge/Java-25-orange)](https://adoptium.net/temurin/releases/?version=25)
[![License: MIT](https://img.shields.io/badge/license-MIT-green)](LICENSE)

プレイヤーが死ぬたびに、直前の様子をリプレイとして保存する[Paper](https://papermc.io/)プラグインです。

- 生きているプレイヤー全員を常に録画します。プレイヤー側にmodは要りません。
- 死亡の1秒後に保存するので、死亡の瞬間まで映ります。その前に切断したときやサーバーが止まるときは、その時点で保存します。
- 直前の約1分が映ります。途中で別のディメンションへ移っていても途切れません。
- ほかのプラグインは、リプレイの保存が確実になるまで、プレイヤーの切断やサーバーの停止を待てます。
- リプレイをサーバーで[動画に変換](#動画にする)できます。

リプレイは、クライアントmodの[Flashback](https://modrinth.com/project/flashback)で再生できます。サーバーにほかのプラグインは要りません。

## 必要なもの

- Paper 26.4.1とJava 25。録画にサーバー内部のクラスを使うので、ほかのバージョンではプラグインが自分で無効になります。SpigotとFoliaには対応していません。
- 描画距離10で、プレイヤー1人あたり約10MBのメモリ。速く移動するとさらに増えます。

## 導入

[Releases](https://github.com/jukey17/RecordOnDeath/releases/latest) から `RecordOnDeath-<バージョン>.jar` をダウンロードし、サーバーの `plugins/` に置いて、サーバーを起動します。

リプレイは `plugins/RecordOnDeath/replays/<プレイヤー名>/` に、時刻を名前にして保存されます。設定は `plugins/RecordOnDeath/config.yml` にあり、変えたらサーバーを再起動します。

| 設定 | 既定 | 内容 |
| --- | --- | --- |
| `seconds` | `60` | リプレイに最低限残す、保存までの秒数。5から600まで。実際は最大で10秒長くなる |
| `replays-per-player` | `50` | プレイヤーごとに残す本数。超えると古いものから消える。`0` ですべて残す |

## 制限

- 録画は参加したときに始まります。リプレイはそれより前には遡りません。
- スペクテイターは録画しません。
- 本人のメニュー、持ち物、体力の表示は、リプレイに入りません。
- 本人が立てる音は、よくあるものがリプレイに入ります。足音、泳ぐ音、水に落ちた音、着地してダメージを受けた音と、ブロック、ドア、ボタン、バケツ、瓶の音です。ヤギの角笛、染色、錆止めなど、まれなものは入りません。ダメージを受けた音、死亡の音、食べる音は、Flashbackでは鳴りませんが、[動画](#動画にする)には入ります。

## 動画にする

`video/` は、リプレイを、プレイヤーを後ろから映すMP4の動画とサムネイルに変換します。Dockerの中で本物のMinecraftクライアントを動かします。グラフィックボードもアカウントも要りません。x86-64のマシンと8GBの空きメモリが必要で、60秒のリプレイ1本に、2コアで約3分かかります。

```bash
docker build -t record-on-death-video video
mkdir -p videos
video/render.sh plugins/RecordOnDeath/replays videos
```

新しいリプレイができたら、最後のコマンドをもう一度実行します（タイマーなどで繰り返せます）。変換するのは、まだ動画の無いものだけです。`replays/Steve/x.zip` は `videos/Steve/x.mp4` と `x.jpg` になります。変換できなかったリプレイには `x.failed` が付き、`--retry` を付けるまで飛ばします。

| オプション | 既定 | 内容 |
| --- | --- | --- |
| `--camera` | `third` | `third` は後ろから、`first` は本人の視点 |
| `--back`、`--up`、`--pitch` | `4`、`0.5`、`0` | `third` のときの、目の位置から後ろと上へのブロック数と、下へ向ける角度 |
| `--width`、`--height`、`--fps` | `1280`、`720`、`30` | |
| `--bitrate` | `6000000` | 1秒あたりのビット数 |
| `--timeout` | `900` | 1本にかける秒数の上限 |

コンテナの上限は、環境変数 `RENDER_CPUS`（`2`）と `RENDER_MEMORY`（`8g`）で変えられます。

次の方法で速くできます。

- `RENDER_CPUS` で、使うコアを増やす。4コアでは、約3分が約2分になります。4コアより増やしても、あまり速くなりません。
- `--fps 24` や `--width 960 --height 540` で、描く量を減らす。それぞれ10〜20%短くなります。
- AMDかIntelのグラフィックボードで描く。`RENDER_GPU` に、`/dev/dri/renderD128` のようなレンダーノードを指定します。AMDのCPUに内蔵されたGPUでは、2コアで1分もかかりません。Intelでは試していません。それでもCPUで描いているときは、ログに `Using graphics device: llvmpipe` と出ます。

ログの `times:` の行には、段階ごとにかかった時間が出ます。

- ゲームの音が、カメラの位置で聞こえるように入ります。BGMは入りません。古い版のプラグインで録画したリプレイでは、録画された本人の足音と、ブロックを置く音と壊す音が入りません。
- 暗い場所は明るく映します。
- スキンは初回にMojangから取得し、`videos/.skins` に保存します。リプレイは、ネットワークに繋がない状態で開きます。
- イメージのMinecraftの版は、リプレイを録画したサーバーと同じでなければなりません。今は26.4.1です。
- **イメージを公開しないでください。** 再配布できないMinecraftとFlashbackが入っています。このリポジトリにはどちらも含まれず、ビルドのときに取得します。

## ほかのプラグインから使う

ServicesManagerから `RecordOnDeath` を取得すると、リプレイの保存を待てます。

```java
RecordOnDeath replays = Bukkit.getServicesManager().load(RecordOnDeath.class);
replays.whenSettled(player.getUniqueId()).thenRun(() -> player.teleport(target));
replays.whenAllSettled().thenRun(Bukkit::shutdown);
```

`paper-plugin.yml` には次を書きます。

```yaml
dependencies:
  server:
    RecordOnDeath:
      load: BEFORE
      required: true
      join-classpath: true
```

## ビルド

Java 25で次を実行します。jarは `build/libs/` にできます。初回はサーバーをダウンロードするので、数分かかります。

```bash
./gradlew build
python3 -m unittest discover -s video/tests   # video/ のテスト
```

`recorder/` は、死亡のことを知らない独立したライブラリです。`ReplayRecorder` が、指定したプレイヤーの直前の様子を保ち、求められたときに保存します。誰を録画し、いつ保存するかは `src/` のプラグインが決めます。プラグインのjarには、このライブラリも入ります。

Minecraftの別のバージョンに対応させるときは、`gradle.properties` の `paperApi` と `paperDevBundle`、`paper-plugin.yml` の `api-version`、`ReplayRecorder.MINECRAFT_VERSION` を変えます。そのうえで、`Packets` の一覧を、そのバージョンのFlashbackが再生できるパケットと比べます。再生できないパケットが1つでもあると、Flashbackが落ちるためです。

## リリース

`gradle.properties` の `version` を新しいバージョンにして、`main` に入れます。

GitHub Actionsがテストとビルドを行い、`v0.1.0` のようなタグを作って、jarとそのSHA-256を付けたReleaseを公開します。同じバージョンのタグがすでにあるとき、バージョンが `-SNAPSHOT` で終わるとき、テストに失敗したときは公開しません。`0.2.0-beta.1` のようにそのほかのハイフンの付いたバージョンは、プレリリースになります。

## ライセンス

[MIT License](LICENSE)

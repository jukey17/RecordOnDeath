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
- リプレイをサーバーで[動画に変換](#動画にする)できます。[Discordの通話の声](#ボイスチャットの声を入れる)も入れられます。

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
| `voice-url` | | [通話の声](#ボイスチャットの声を入れる)を録音するBotのアドレス |

## 制限

- 録画は参加したときに始まります。リプレイはそれより前には遡りません。
- スペクテイターは録画しません。
- 本人のメニュー、持ち物、体力の表示は、リプレイに入りません。
- 本人が立てる音は、よくあるものがリプレイに入ります。足音、泳ぐ音、水に落ちた音、着地してダメージを受けた音と、ブロック、ドア、ボタン、バケツ、瓶の音です。ヤギの角笛、染色、錆止めなど、まれなものは入りません。ダメージを受けた音、死亡の音、食べる音は、Flashbackでは鳴りませんが、[動画](#動画にする)には入ります。

## 動画にする

`video/` は、リプレイを、プレイヤーを後ろから映すMP4の動画とサムネイルに変換します。Dockerの中で本物のMinecraftクライアントを動かします。画面もアカウントも要りません。x86-64のLinuxマシンが必要です。GPUは、あれば使えます。

| | [CPUのみ](#cpuのみ) | [GPUあり](#gpuあり) |
| --- | --- | --- |
| 想定 | VPSなどの借りたサーバー | 自宅のサーバー |
| 準備 | 不要（既定） | ドライバーが動くマシンで、`RENDER_GPU=1` を指定 |
| 空きメモリ | 8GB | 8GB |
| 60秒のリプレイの測定例 | 2コアで3分、メモリは5GB | 2コアと、AMDのノートPC向けCPUの内蔵GPUで50秒、メモリは4GB |

測定例は、1台のマシンで1本のリプレイを変換した値で、環境やリプレイによって変わります。段階ごとの時間は、ログの `times:` の行で確かめられます。

イメージをビルドし、動画を置くディレクトリを作ります。

```bash
docker build -t record-on-death-video video
mkdir -p videos
```

次のどちらかで、リプレイを変換します。

```bash
video/render.sh plugins/RecordOnDeath/replays videos                # CPUのみ
RENDER_GPU=1 video/render.sh plugins/RecordOnDeath/replays videos   # GPUあり
```

新しいリプレイができたら、同じコマンドをもう一度実行します（タイマーなどで繰り返せます）。変換するのは、まだ動画の無いものだけです。`replays/Steve/x.zip` は `videos/Steve/x.mp4` と `x.jpg` になります。変換できなかったリプレイには `x.failed` が付き、`--retry` を付けるまで飛ばします。

| オプション | 既定 | 内容 |
| --- | --- | --- |
| `--camera` | `third` | `third` は後ろから、`first` は本人の視点 |
| `--back`、`--up`、`--pitch` | `4`、`0.5`、`0` | `third` のときの、目の位置から後ろと上へのブロック数と、下へ向ける角度 |
| `--width`、`--height`、`--fps` | `1280`、`720`、`30` | |
| `--bitrate` | `6000000` | 1秒あたりのビット数 |
| `--voice-volume`、`--game-volume` | `1`、`1` | [通話の声](#ボイスチャットの声を入れる)とゲームの音の大きさ。0から10まで。`0.5` で半分 |
| `--timeout` | `900` | 1本にかける秒数の上限 |

| 環境変数 | 既定 | 内容 |
| --- | --- | --- |
| `RENDER_CPUS` | `2`（1コアのマシンでは `1`） | コンテナが使えるコア数 |
| `RENDER_MEMORY` | `8g` | コンテナが使えるメモリ |
| `RENDER_GPU` | | `1` でGPUを使う |

- ゲームの音が、カメラの位置で聞こえるように入ります。BGMは入りません。古い版のプラグインで録画したリプレイでは、録画された本人の足音と、ブロックを置く音と壊す音が入りません。
- 暗い場所は明るく映します。
- スキンは初回にMojangから取得し、`videos/.skins` に保存します。リプレイは、ネットワークに繋がない状態で開きます。
- イメージのMinecraftの版は、リプレイを録画したサーバーと同じでなければなりません。今は26.4.1です。
- **イメージを公開しないでください。** 再配布できないMinecraftとFlashbackが入っています。このリポジトリにはどちらも含まれず、ビルドのときに取得します。

### CPUのみ

すべてのフレームをCPUで描くので、かかる時間はコア数で変わります。

- 測定例のリプレイでは、1コアで6分、2コアで3分、4コアで2分でした。4コアより増やしても、あまり速くなりませんでした。コア数は `RENDER_CPUS` で指定します。
- `--fps 24` と `--width 960 --height 540` では、それぞれ10〜20%短くなりました。
- 遅いマシンで、リプレイが `exit=5` か `exit=124` で失敗するときは、`--timeout` を延ばします。
- `exit=137` は、メモリが足りなかったことを表します。マシンに余裕があれば `RENDER_MEMORY` を増やします。測定例のリプレイでは、4GBでは足りず、解像度を下げても失敗しました。

Minecraftのサーバーと同じマシンで変換するときは、サーバーの分を残してください。CPUが混んだときはコンテナが譲りますが、メモリが足りないときは譲りません。コアやメモリが足りなければ、リプレイを別のマシンにコピーして変換できます。必要なのは `video/` とリプレイだけで、サーバーは要りません。

### GPUあり

AMDとIntelのGPUを、Linuxに付属するドライバーで使えます。試したのはAMDだけです。NVIDIAには対応していません。

1. `ls /dev/dri` で、`renderD128` のような名前があることを確かめます。無ければ、ドライバーが読み込まれていません。カーネルを `nomodeset` 付きで起動しているときなどに起こります。
2. `RENDER_GPU=1` を付けて変換します。使えるGPUが無ければ、理由を出して止まります。
3. ログの `Using graphics device:` の行に、GPUの名前が出ていることを確かめます。`llvmpipe` と出ていれば、CPUで描いています。

GPUが複数あるときは、`RENDER_GPU` に `/dev/dri/renderD129` のようなパスを指定して選びます。

## ボイスチャットの声を入れる

`voice/` は、Discordの通話を録音するBotです。直近の2分間をメモリにだけ保ちます。死亡のたびに、プラグインが同じ区間の声をリプレイのzipに入れます。声は[動画](#動画にする)で聞こえます。Flashbackで直接再生したときは聞こえません。プレイヤー側に必要なものはありません。この設定をしない限り、通話は録音されません。

**通話にいる全員に録音することを知らせ、同意を得てください。リプレイや動画を受け取った人は、全員の声を聞けます。**

Botは、だれかがボイスチャンネルにいて、Minecraftサーバーに1人以上がログインしている間だけ参加します。ステータスで、Botの状態が分かります。

| ステータス | 意味 |
| --- | --- |
| オフライン | 通話に参加していない。録音していない |
| オンライン、「Recording this call」 | 通話に参加している |
| 取り込み中、「Saving the replay of a death」 | 通話に参加していて、声の入ったリプレイを保存している。約10秒表示する |

全員の声を、だいたい同じ大きさにそろえて1つに混ぜます。

### 導入

1. [Discord Developer Portal](https://discord.com/developers/applications)でアプリケーションを作ります。BotのページでReset Tokenを押してトークンを発行します。privileged intentは不要です。
2. `https://discord.com/oauth2/authorize?client_id=<application ID>&scope=bot&permissions=1049600` を開いてDiscordサーバーに招待します。権限はView ChannelとConnectです。
3. Discordの設定で開発者モードを有効にします。ボイスチャンネルを右クリックしてIDをコピーします。
4. 自分だけが読めるファイル `voice.env` を作り、次の2行を書きます。

   ```ini
   DISCORD_TOKEN=<token>
   VOICE_CHANNEL=<channel ID>
   ```

5. Botをビルドして動かします。

   ```bash
   docker build -t record-on-death-voice voice
   docker run -d --restart unless-stopped --name record-on-death-voice --env-file voice.env -p 127.0.0.1:8765:8765 record-on-death-voice
   ```

6. `plugins/RecordOnDeath/config.yml` に `voice-url: http://127.0.0.1:8765/voice` を書き、サーバーを再起動します。

トークンはパスワードと同じように扱ってください。Minecraftサーバーもコンテナで動いている場合、`127.0.0.1` では届きません。両方を同じDockerネットワークに入れ、`voice-url` を `http://record-on-death-voice:8765/voice` にします。

`voice.env` には、次の任意の設定も書けます。

| 設定 | 既定 | 内容 |
| --- | --- | --- |
| `VOICE_SECONDS` | `120` | Botが保つ秒数。30から900まで。リプレイの長さより十分に長くする。リプレイは `seconds` に10秒を足した長さで、サーバーの処理が遅いとさらに長い |
| `VOICE_EXCLUDE` | | 録音しない人のユーザーID。カンマで区切る |
| `VOICE_DELAY_MS` | `200` | 声がBotに届くまでのミリ秒。0から3000まで。動画で声が遅れて聞こえるなら増やし、早く聞こえるなら減らす |

### 制限

- Botに認証はありません。同じマシンの利用者は、直近の通話を取り出すことも、ログイン中の人数を偽ってBotに知らせることもできます。上のコマンドのとおり、ポートはそのマシンだけに公開してください。
- `VOICE_EXCLUDE` の人の声も、ほかの人のマイクに入れば録音されます。
- Botが通話に入ってから約0.5秒は録音できません。
- Botは、最初のプレイヤーがログインした数秒後に参加し、最後のプレイヤーがログアウトすると退出します。Minecraftサーバーが異常終了したときは、約30秒以内に退出します。
- Discordが変更の頻度を制限しているため、ステータスの切り替わりは最大で5秒遅れます。
- プラグインとBotは同じバージョンのものを使ってください。ログイン中の人数を知らせるプラグインがないと、Botは通話に参加しません。
- Botが5秒以内に応答しないときは、リプレイは声なしで保存され、サーバーのログに警告が出ます。
- 動画では声とゲーム音の終わりがそろうため、死亡の場面で合います。リプレイの途中でサーバーの処理が遅れたときは、それより前の声が、遅れた分だけ映像より早く聞こえます。
- Botが別のマシンにあるときは、両方の時計を合わせてください。時計の差がそのまま声のずれになります。
- Discordは、Botが音声を受信できることを保証していません。Discordの変更で動かなくなることがあります。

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
(cd voice && npm ci && npm test)              # voice/ のテスト。Node.js 24.17以降が必要
```

`recorder/` は、死亡のことを知らない独立したライブラリです。`ReplayRecorder` が、指定したプレイヤーの直前の様子を保ち、求められたときに保存します。誰を録画し、いつ保存するかは `src/` のプラグインが決めます。プラグインのjarには、このライブラリも入ります。

Minecraftの別のバージョンに対応させるときは、`gradle.properties` の `paperApi` と `paperDevBundle`、`paper-plugin.yml` の `api-version`、`ReplayRecorder.MINECRAFT_VERSION` を変えます。そのうえで、`Packets` の一覧を、そのバージョンのFlashbackが再生できるパケットと比べます。再生できないパケットが1つでもあると、Flashbackが落ちるためです。

## リリース

`gradle.properties` の `version` を新しいバージョンにして、`main` に入れます。

GitHub Actionsがテストとビルドを行い、`v0.1.0` のようなタグを作って、jarとそのSHA-256を付けたReleaseを公開します。同じバージョンのタグがすでにあるとき、バージョンが `-SNAPSHOT` で終わるとき、テストに失敗したときは公開しません。`0.2.0-beta.1` のようにそのほかのハイフンの付いたバージョンは、プレリリースになります。

## ライセンス

[MIT License](LICENSE)

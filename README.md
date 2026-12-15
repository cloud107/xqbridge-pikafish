# 皮卡鱼复盘 · XQBridge

在安卓手机上复盘中国象棋。找出哪一手先脱谱、哪一手让局势逆转，再沿着皮卡鱼的绿箭头试走。不用另装引擎，粘贴棋谱后可以离线分析。

**[下载安卓版 APK](https://github.com/cloud107/xqbridge-pikafish/releases/latest/download/XQBridge-arm64-v8a.apk)**　·　[76 秒横版介绍](https://github.com/cloud107/xqbridge-pikafish/releases/download/v2.0.9/XQBridge-Intro-Wide-zh.mp4)　·　[53 秒竖版介绍](https://github.com/cloud107/xqbridge-pikafish/releases/download/v2.0.9/XQBridge-Intro-zh.mp4)　·　[发布说明与校验值](https://github.com/cloud107/xqbridge-pikafish/releases/latest)

**请只用于赛后复盘。** 软件不支持实时同步对局。请尊重对手，勿在对弈中使用引擎作弊。

[![第六回合的红车，进还是退？从天天象棋 QQ 分享导入到支线试走](docs/preview.jpg)](https://github.com/cloud107/xqbridge-pikafish/releases/download/v2.0.9/XQBridge-Intro-Wide-zh.mp4)

## 安装

需要 **Android 8.0 或以上、64 位 ARM 系统**。用手机打开上面的 APK 链接，下载完成后按系统提示安装。如需手动选择附件，请选 `XQBridge-arm64-v8a.apk`。安装包已包含皮卡鱼引擎、NNUE 权重和开局库。

如果手机上已有同包名的调试版，正式签名不同，无法直接覆盖。请先保留旧版并导出需要的棋谱。卸载会清除本地数据。后续同签名正式版可以覆盖更新。

## 跟着视频走一遍

1. 复制[示例棋谱](docs/Example.pgn)的全部文字。打开 **… → 导谱与工具 → 粘贴 / 手动输入**，点「导入」。本地 PGN、FEN 无需登录。
2. 点 **查脱谱**。第 6 回合，红方「车二退二」是主线中第一手未被当前开局库收录的棋。库里此处只有「车二平三」一种记录。脱谱本身不能判断好坏。
3. 点 **查漏招**，选扫描精度。点报告里的第 6 回合，比较红色的实战走法和绿色的引擎首选。示例视频里，皮卡鱼建议「车二进三」。不同设备、深度和计算时间可能给出不同结果。
4. 在走前局面点 **走首选** 试走。点 **支线 · 回主线** 可以回到分岔点，保留原谱。底部的「皮卡鱼首选」还能展开多路分析。

**查脱谱** 对标准开局的前 12 回合逐手检查。按棋盘局面和轮到哪方走来匹配，支持左右镜像和不同走子顺序。若当前局面没有后续资料，会提示覆盖范围不足。

## 天天象棋导入

在天天象棋中打开已结束的对局，点 **分享 → QQ**。若系统弹出应用选择器，选「皮卡鱼复盘」即可跳转，无需把棋谱发给好友。若没有弹出选择器，也可以在导谱工具中粘贴分享链接或棋谱编号。

首次在线取谱需要 QQ 授权，能否取谱取决于第三方服务和账号权限。导入含棋手编号的对局后，可从 **… → 我的棋手** 设置默认在下方的棋手。

这是独立的棋后学习工具，与腾讯、天天象棋和皮卡鱼项目没有官方隶属关系。请遵守比赛及平台规则。

## 数据和隐私

皮卡鱼分析和开局库查询在本机进行。在线导谱会连接腾讯相关服务。应用在本机保存登录会话、引擎设置和棋手选择，最近的分享信息和棋谱保存在应用缓存中。重要的棋谱请自行导出备份，清除缓存可能丢失最近的棋谱。

## 构建与来源

使用 JDK 17 和 Android SDK 34，在项目根目录运行以下命令。

```sh
./gradlew testReleaseUnitTest lintRelease assembleRelease
```

未签名文件位于 `app/build/outputs/apk/release/app-release-unsigned.apk`。如需自行签名，可用自己的密钥设置 `XQBRIDGE_KEYSTORE`、`XQBRIDGE_KEY_ALIAS` 和 `XQBRIDGE_STORE_PASSWORD` 后执行 `scripts/sign-release.sh`。请勿把密钥或密码提交到仓库。

- **引擎**　[Pikafish 2026-09-06](https://github.com/official-pikafish/Pikafish/releases/tag/Pikafish-2026-09-06)，[GPLv3](app/src/main/assets/pikafish/Copying.txt)。[Android JNI 对应源码与重建步骤](third_party/pikafish-android/README.md)随本仓库发布。
- **神经网络**　[NNUE 使用条款](app/src/main/assets/pikafish/NNUE-License.md)另行适用。仅限合法用途，未经许可不得商用。
- **开局库**　[Chinese Chess Practical Dataset](https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset/tree/368a47a947773dd8692c026e286dd19b6277b993) © 2026 Yu-Han Tseng，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。[生成工具](scripts/BuildOpeningBook.java)对标准开局的对局和开局记录去重、校验前 24 手，按局面汇总为 210,427 个索引项。
- **依赖**　[第三方组件说明](app/src/main/assets/licenses/NOTICE.txt)。
- **视频**　使用示例棋局及应用界面，按深度 16 的引擎结果演示。横版中的 QQ 分享流程为操作示意，实际界面因机型和默认设置而异。中文合成配音使用 [MeloTTS](https://github.com/myshell-ai/MeloTTS)，配有[横版中文字幕](https://github.com/cloud107/xqbridge-pikafish/releases/download/v2.0.9/XQBridge-Wide-zh.srt)。

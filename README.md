# LightTV

LightTV 是一款 Android 电视直播播放器。应用内置 rtp2httpd M3U 地址，打开即可播放。

## 遥控器

| 按键 | 全屏播放 | 频道与节目单 |
| --- | --- | --- |
| 左 | 打开频道列表和节目单 | 回到频道列表 |
| 右 | 切换下一条线路 | 进入节目单 |
| 上 / 下 | 上一个 / 下一个频道 | 浏览当前栏的频道或节目 |
| 确认 | 打开频道列表。列表读取失败时重试 | 播放频道 |
| 返回 | 退出应用 | 关闭叠层 |

频道按播放列表顺序排列。半透明叠层保留背景直播画面。左侧显示台标、当前节目和播出进度，右侧显示焦点频道的节目时间表。左右键在两栏间切换，当前播出节目使用强调色。

EPG 依次尝试 M3U 文件头的 `x-tvg-url`、`url-tvg`，以及 rtp2httpd 的同目录 `epg.xml`、`epg.xml.gz`。节目源可以覆盖比播放列表更多的频道。匹配频道名称和别名时支持常见央视台名写法。文本 `tvg-id` 优先精确匹配，数字 ID 优先按台名核对，避免不同来源的本地编号碰撞。应用启动后会后台加载和定时刷新节目单。若节目源未覆盖当前时段，节目单定位到最近有数据的日期并标注该日期。节目时间使用电视的时区。频道未匹配时会显示节目源提供的几个频道名称或 ID，便于核对实际 XMLTV。

## FCC 换台

播放保留 M3U 的 `fcc`、`fcc-type` 参数，FCC 加速由 rtp2httpd 和运营商的 FCC 服务完成。当前频道稳定播放时，应用尝试用 Media3 预载一个同源目标频道的压缩数据，旧频道在此期间继续播放。收到预载完成通知或最多等待 300 毫秒后，用同一个播放器接管目标源。没有可用预载或预载出错时直接换台。换台过程使用单路视频解码，无需抓取截图。预载期间可短时并发两路网络请求，解码器重置期间仍可能出现短暂黑屏。

## 4K 播放

4K 黑屏可能由吞吐不足、编码格式或电视的硬件解码能力引起。基于播放器返回的错误，应用会分别提示解码失败、网络失败或等待首帧超时，并尝试频道提供的备用线路。

## 构建与验证

需要 JDK 17 或 21、Android SDK Platform 35 和 Build-Tools 35.0.0。首次构建需要联网下载 Gradle 和依赖。在 Bash 中从仓库根目录运行以下命令，在提示处粘贴默认的 M3U 地址，包含服务器所需的查询参数。

```bash
export ANDROID_HOME=/path/to/android-sdk
read -rs -p '输入默认 M3U 地址: ' LIGHTTV_PLAYLIST_URL
echo
export LIGHTTV_PLAYLIST_URL
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
unset LIGHTTV_PLAYLIST_URL
```

调试签名 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，支持 Android 5.0（API 21）及以上。可复制到电视安装，或执行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`。覆盖安装需要相同的签名证书。

未设置默认地址时，构建使用文档示例地址。打包令牌可从 APK 提取，请私下分发含令牌的包。真机验证时请检查遥控器焦点、节目时间、4K 频道、备用线路和重启后恢复。

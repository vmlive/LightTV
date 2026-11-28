# LightTV

LightTV 是一款 Android 电视直播播放器。应用内置 rtp2httpd M3U 地址，打开即可播放。

## 遥控器

| 按键 | 全屏播放 | 频道与节目单 |
| --- | --- | --- |
| 左 | 打开频道与节目时间网格 | 向前移动 30 分钟 |
| 右 | 切换下一条线路 | 向后移动 30 分钟 |
| 上 / 下 | 上一个 / 下一个频道 | 浏览频道 |
| 确认 | 打开频道列表。列表读取失败时重试 | 播放频道 |
| 返回 | 退出应用 | 关闭叠层 |

频道按播放列表顺序排列。左侧固定频道名和台标，右侧是两小时节目时间网格。顶部显示所选节目的标题、频道和起止时间。正在播出的节目使用强调色，浏览时直播继续播放。

EPG 依次尝试 M3U 文件头的 `x-tvg-url`、`url-tvg`，以及 rtp2httpd 的同目录 `epg.xml`、`epg.xml.gz`。节目源可以覆盖比播放列表更多的频道。匹配频道名称和别名时支持常见央视台名写法。文本 `tvg-id` 优先精确匹配，数字 ID 优先按台名核对，避免不同来源的本地编号碰撞。应用启动后会后台加载和定时刷新节目单。若节目源未覆盖当前时段，网格定位到最近有数据的日期并标注该日期。节目时间使用电视的时区。频道未匹配时会显示节目源提供的几个频道名称或 ID，便于核对实际 XMLTV。

## FCC 换台

播放保留 M3U 的 `fcc`、`fcc-type` 参数，FCC 加速由 rtp2httpd 和运营商的 FCC 服务完成。应用复用一个播放器和原生 SurfaceView，换台时不再并发打开两路直播，并提高重缓冲门槛以减少连续卡顿。切换时尽量保留旧画面，解码器重置时仍可能短暂黑屏。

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

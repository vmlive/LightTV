# LightTV

LightTV 是一个免配置的 Android 电视直播播放器。安装后打开应用，即可加载打包时指定的 rtp2httpd M3U 频道列表，使用 Android Media3 原生全屏播放。首次启动自动播放首个频道，之后记住上次观看的频道。

## 遥控器操作

| 按键 | 全屏播放 | 频道列表 |
| --- | --- | --- |
| 确认 / OK | 打开频道列表 | 确认分组或播放频道 |
| 上 / 下 | 上一个 / 下一个频道 | 浏览当前列 |
| 左 / 右 | 切换线路 | 在分组和频道两列之间切换 |
| 返回 | 退出应用 | 关闭频道列表 |

同一分组内的同名频道和 rtp2httpd 标记的多线路会合并显示。频道列表读取 M3U 中的 `tvg-logo`，缺少台标或图片加载失败时显示电视图标。全屏换台时只显示画面，当前频道的线路全部失败时才提示播放错误。列表加载失败时，按确认键重新读取。

## 构建

需要 JDK 17 或 21、Android SDK Platform 35 和 Build-Tools 35.0.0。Gradle 8.9 Wrapper 会校验下载的 Gradle 分发包。依赖首次下载需要联网。

在 Bash 中从仓库根目录运行以下命令，在提示处粘贴完整的 M3U 地址。如果服务器启用了鉴权，在地址中保留 `r2h-token` 查询参数。

```bash
export ANDROID_HOME=/path/to/android-sdk
read -rs -p '输入 M3U 频道列表 URL: ' LIGHTTV_PLAYLIST_URL
echo
export LIGHTTV_PLAYLIST_URL
./gradlew :app:assembleDebug
unset LIGHTTV_PLAYLIST_URL
```

调试签名 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。最低安装版本为 Android 5.0（API 21）。复制到电视后安装，或连接 ADB 后执行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`。从旧版覆盖安装时需要使用相同的签名密钥。

该版本读取 `/playlist.m3u`，频道、分组和流地址由服务器维护。未设置 `LIGHTTV_PLAYLIST_URL` 时，构建使用文档示例地址 `http://192.0.2.1:5140/playlist.m3u`。打包进 APK 的访问令牌可被提取，请私下分发含令牌的安装包。

## 开发与验证

- `Playlist.java` 解析 M3U 分组、相对地址、台标和多线路。配置中的 rtp2httpd 令牌仅自动附加给同协议、同主机和同端口的流地址和台标地址。
- `PlayerActivity.java` 控制 Media3 ExoPlayer、遥控器、线路回退和频道记忆。`ChannelMenu.java` 提供双栏频道界面，用 Glide 加载并缓存台标。服务端可提供 PNG、JPEG 或 WebP 等位图。
- 播放器支持常见 HTTP MPEG-TS 和 HLS 直播。实际解码取决于电视硬件及流的编码。使用 HTTPS 列表时，请提供 HTTPS 线路。HTTP 列表会启用明文流量。
- 使用 `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 运行构建、M3U 单元测试和 Android Lint。真机验证时，从电视主屏启动应用，测试自动播放、两列焦点、换台、线路失败后回退，以及重启后恢复频道。

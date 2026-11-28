# LightTV

LightTV 是一款 Android 电视直播播放器。应用内置默认的 rtp2httpd M3U 地址，可直接启动，也可用手机扫码更换频道列表。

## 遥控器

| 按键 | 全屏播放 | 频道与节目单 |
| --- | --- | --- |
| 左 | 打开叠加在直播画面上的频道列表和节目单 | 移回左侧，或选中分组按钮 |
| 右 | 切换下一条线路 | 移到节目单，再移到「扫码导入」 |
| 上 / 下 | 上一个 / 下一个频道 | 浏览频道或节目 |
| 确认 | 打开频道列表。列表读取失败时重试 | 播放频道，或按下当前按钮 |
| 返回 | 退出应用 | 关闭叠层 |
| 菜单 | 直接打开扫码导入 | 直接打开扫码导入 |

左侧频道列表显示台标、正在播出的节目和播出进度，右侧节目单随频道焦点更新。用左键移到分组按钮，再按确认键选择分组。移动焦点浏览节目时，当前直播会继续播放。

EPG 优先读取 M3U 文件头的 `x-tvg-url` 或 `url-tvg`。对于未声明 EPG 的 `playlist.m3u`，会尝试同目录下的 `epg.xml`。支持 XMLTV 和 gzip 压缩的 XMLTV。按 `tvg-id` 匹配节目，也可使用 `tvg-name` 或频道名匹配 XMLTV 的显示名称。缺少 EPG 或加载失败时，频道仍可播放。节目时间使用电视的时区。

## 手机扫码导入

1. 将手机和电视接到同一局域网。在电视按左键打开叠层，按右键移动到「扫码导入」，按确认键显示二维码。
2. 用手机相机扫描电视二维码。如果扫描工具未打开网页，就在手机浏览器打开扫描到的地址。在网页粘贴完整的 M3U URL，点击「发送到电视」。
3. 电视读取成功后应用并保存新列表。验证失败时保留原列表，重新打开扫码页即可再次提交。

二维码是电视临时开启的局域网配对入口，单次使用，5 分钟后失效。手机网页和电视之间使用局域网 HTTP，请在可信局域网使用。配对页不经过第三方服务。访客 Wi-Fi 隔离可能阻止手机访问电视。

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

未设置默认地址时，构建使用文档示例地址，可在电视上通过扫码设置实际地址。打包令牌可从 APK 提取，请私下分发含令牌的包。真机验证时请检查遥控器焦点、节目时间、手机扫码、无效列表回退和重启后恢复。

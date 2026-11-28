# LightTV

LightTV 是一个面向 Android 电视的轻量直播 APK。安装后从电视应用列表打开，即会横屏全屏进入打包时指定的 rtp2httpd 播放页面。电视端无需填写服务器地址或导入播放列表。

## 构建自己的 APK

需要 JDK 17 或 21，以及 Android SDK Platform 35 和 Build-Tools 35.0.0。项目提供 Gradle 8.9 Wrapper，首次构建需要联网下载构建依赖。请先在 Android Studio 的 SDK Manager 安装对应 SDK，或执行 `sdkmanager "platforms;android-35" "build-tools;35.0.0"`。

在 Bash 中从仓库根目录执行以下命令。提示出现时粘贴完整的 Web 播放地址，直接回车。

```sh
export ANDROID_HOME=/path/to/android-sdk
read -rs -p '输入播放器页面 URL: ' LIGHTTV_PLAYER_URL
echo
export LIGHTTV_PLAYER_URL
./gradlew :app:assembleDebug
unset LIGHTTV_PLAYER_URL
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，使用 Android 调试签名，可供自用和测试。重复安装更新时，请保留原有签名密钥。

`LIGHTTV_PLAYER_URL` 使用服务器的 `/player` 页面，例如 `http://192.0.2.1:5140/player`。启用鉴权时，填入包含 `r2h-token` 查询参数的完整页面地址。未设置该变量时，构建使用文档示例地址，便于编译和静态检查。

## 在电视上使用

1. 将 APK 传到 Android 6.0 或更高版本的电视，在文件管理器中安装。也可先连接 ADB，然后运行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`。
2. 从电视应用列表打开 **LightTV**。遇到页面加载错误时，用遥控器确认键重试。
3. 支持键盘快捷键的 rtp2httpd 版本可使用上下键切换频道，确认键由应用转为页面的 Enter 键。返回键会先关闭视频全屏层，再退出应用。频道菜单和其他操作由服务端页面提供，具体行为取决于服务器版本。

## 开发与验证

- `app/src/main/java/cn/ihoop/lighttv/PlayerActivity.java` 包含 WebView、全屏、遥控器确认键和重试。WebView 允许播放器使用 JavaScript 和本地存储，顶层导航限定在配置的服务器来源。
- `app/src/main/AndroidManifest.xml` 注册 Android TV 启动入口和应用横幅。HTTP 部署会启用明文流量，HTTPS 部署保持明文禁用。
- rtp2httpd 内置页面读取服务端配置的 M3U，并负责直播、换台和解码。频道变动在服务器维护。电视的系统 WebView 和硬件决定可播放的编码格式。
- 在仓库根目录运行 `./gradlew :app:assembleDebug :app:lintDebug` 做构建与静态检查。真机验证时，请从电视桌面启动，确认能播放两个频道、使用遥控器换台，并在返回桌面后停止播放。电视无法播放时，先用电视浏览器打开同一播放器页面检查网络、鉴权和编码兼容性。

打包时传入的令牌可从 APK 提取，含令牌的包请私下分发。公网部署优先使用 HTTPS。公开源码使用文档示例地址。

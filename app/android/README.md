# 轻籁 (Qing)

轻籁是一款离线优先的 Android 本地音乐播放器，基于 media3/ExoPlayer 与自研 10 段均衡器 DSP 管线，注重流畅的交互与细腻的播放体验。

## 功能特性

- **本地音乐播放**：扫描设备音频库，支持歌曲 / 歌手 / 专辑 / 流派 / 歌单多维分组浏览，拼音首字母侧边栏快速定位
- **后台播放**：前台服务 + 通知栏控制 + 媒体会话，支持蓝牙耳机控制与音频焦点管理
- **自研均衡器**：10 段 EQ（低音增强、虚拟环绕），基于 media3 `AudioProcessor` 管线实现，支持预设与自定义配置的导入 / 导出
- **歌词**：通过 lrclib.net 在线搜索下载，支持本地歌词文件读取与编辑，全屏歌词展示
- **歌单管理**：创建 / 重命名 / 删除 / 拖拽排序，支持 JSON 格式导出与导入
- **个性化**：深浅色模式、多套主题色、高亮色自定义、应用图标切换、中英文切换
- **其他**：桌面长按快捷方式（均衡器开关）、应用内更新检查、扫描过滤器、歌曲隐藏、封面编辑

## 系统要求

- Android 11（API 30）及以上
- `READ_MEDIA_AUDIO` 存储权限（Android 13+ 细分媒体权限）

## 构建

项目使用 Windows 本机 Gradle 构建（非 wrapper）：

```bash
gradle app:compileDebugKotlin     # 快速类型检查
gradle app:assembleDebug          # 构建调试 APK
gradle app:assembleRelease        # 构建发布 APK（R8 混淆 + 资源压缩 + 签名）
gradle clean                      # 清理构建
```

- 发布签名信息存于根目录 `keystore.properties`（已 gitignore，不进仓库）
- 发布 APK 输出名为 `QingApp_<versionName>_<yyMMdd>.apk`
- 版本号由根目录 `version.json`（`versionCode` / `versionName` / `changelog`）统一驱动

## 项目结构

```
com.gemform.qing/
├── QingApplication.kt     # Application 入口
├── activity/              # 所有 Activity 及其布局/手势辅助类
├── service/               # MusicService 与职责拆分类（通知、焦点、蓝牙、封面解码等）
├── ui/                    # Fragment 与 Dialog（含 player 子包）
├── adapter/               # 列表 Adapter
├── viewmodel/             # MusicViewModel / PlaylistViewModel
├── repository/            # MusicRepository（媒体库扫描与查询）
├── database/              # Room 数据库与 DAO
├── model/                 # Room 实体与数据模型
├── playback/              # 可播放性注册表
├── equalizer/             # 自研 10 段均衡器（Biquad DSP 处理器）
├── manager/               # MusicManager（服务绑定）
├── widget/                # 自定义 View
└── util/                  # 工具集（SAF、歌词、排序、封面、诊断等子包）
```

## 技术栈

| 类别 | 选型 |
|------|------|
| 语言 / 架构 | Kotlin、MVVM + Repository、ViewBinding |
| 播放引擎 | media3 ExoPlayer 1.11.1（含 APE 无损解码扩展） |
| 数据持久化 | Room 2.5.1、DataStore Preferences |
| 网络与序列化 | OkHttp 4.12.0、Gson、kotlinx-serialization |
| UI | Material 3、SmartRefreshLayout、Glide、Kyrie 矢量动画 |
| 中文处理 | pinyin4j（拼音排序）、openccjava（繁简转换） |
| 存储 / 标签 | DocumentFile（SAF）、TagLib |

## 数据与隐私

应用离线优先，仅两个功能产生网络请求：

- **歌词搜索**：主动搜索歌词时，将歌曲名与歌手名发送至 [lrclib.net](https://lrclib.net)
- **更新检查**：访问配置的版本信息地址

用户文件保存在 `Download/Qing/` 下（首次使用需 SAF 授权）：

- `Download/Qing/Lyrics/` 歌词文件
- `Download/Qing/Equalizer/` 均衡器配置
- `Download/Qing/Playlist/` 歌单导出文件

## License

[Apache License 2.0](LICENSE)

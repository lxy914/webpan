# WebPan v0.0.1

个人 NAS 网盘：把服务器上的任意目录映射为虚拟目录，并自动生成相册时间线。

## 下载

| 文件 | 说明 |
|---|---|
| `webpan-0.0.1.jar` | 跨平台，需要 JDK 25+ 运行 |
| `webpan-v0.0.1-windows-x64.exe` | Windows 原生可执行文件（GraalVM native image），无需安装 JDK |

启动方式：

```bash
# jar 版
java -jar webpan-0.0.1.jar

# native 版（Windows）
.\webpan-v0.0.1-windows-x64.exe
```

常用启动参数：

```bash
--webpan.data-dir=D:\webpan-data     # 数据目录（默认 ~/.webpan）
--webpan.auth.password=change-me      # 登录密码（默认 admin，请务必修改）
--webpan.ffmpeg-path=C:\ffmpeg\bin\ffmpeg.exe   # ffmpeg 路径（默认从 PATH 查找）
```

## 功能

- **挂载管理**：服务器任意目录映射为虚拟路径，支持相册开关、手动/定时/监听触发扫描
- **文件管理**：浏览、上传（分块 + 断点续传）、下载、移动、重命名、删除、打包 zip、全盘搜索
- **相册时间线**：按拍摄时间分组（EXIF > 视频元数据 > 文件名日期 > 文件修改时间），日/月/年视图，可拖动时间轴快速定位
- **分享**：链接 + 提取码 + 二维码，支持目录整包下载，下载计数
- **回收站**：删除保留 30 天，可还原或彻底删除
- **在线预览/播放**：图片、视频（字幕、倍速、连播、跨设备播放进度）、音频、PDF、文本
- **缩略图**：图片与视频统一由 ffmpeg 生成（支持 HEIC/AVIF/WebP），按宽度档位缓存，按目录桶自动清理超限缓存

## 运行要求

- jar 版需要 JDK 25+；native 版无 JDK 依赖
- 需要 [ffmpeg](https://ffmpeg.org/download.html)（缩略图生成必需；未安装时缩略图不可用）
- 数据（SQLite 数据库、缩略图、回收站、上传临时文件）默认保存在 `~/.webpan`

## 已知说明

- native 版为 Windows x64 构建（GraalVM 25），由 GitHub Actions 自动编译
- 分享提取码通过查询参数传递，请勿在不可信网络中明文传输
- 备份时请连同 `webpan.db-wal` / `webpan.db-shm` 一起复制，或使用 `VACUUM INTO`

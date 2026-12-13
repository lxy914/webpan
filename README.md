# WebPan 个人 NAS 网盘

一个面向个人 / 家庭场景的自托管网盘：把服务器任意本地目录挂载成虚拟目录，并提供文件管理、相册时间线和分享能力。

## 功能特性

### 文件管理
- **本地目录挂载**：任意物理路径映射为虚拟目录（最长前缀匹配、禁止挂载嵌套、`toRealPath` 防符号链接逃逸）
- **分块上传 + 断点续传**：默认 4MB 分块，同目录同名同文件 24 小时内可续传；浏览器端显示逐文件进度
- **目录分页**：目录列表支持 `offset/limit` 分页与"加载更多"
- **移动 / 批量操作**：单文件或批量移动（目录选择器）、批量删除、批量打包下载
- **全盘搜索**：按文件名搜索（限深度与超时保护）
- **在线预览**：图片、视频、音频、PDF（内嵌）、文本/代码；图片自动生成缩略图（含 WebP）
- **打包下载**：多选或整目录 zip 打包（UTF-8 文件名）
- **回收站**：删除默认软删除，保留 30 天后自动清理，可随时还原或彻底删除

### 相册
- 自动扫描挂载目录中的图片与视频，按拍摄时间生成时间线（图片：EXIF → 文件名 → 修改时间；视频：容器元数据 → 文件名 → 修改时间，规则见下）
- 按日 / 月 / 年分组，支持挂载筛选、跳到指定月份（服务端锚点定位，无需预先加载）、缩略图大小三档切换
- 浏览位置记忆：重新进入相册从上次查看的位置继续，向上滚动自动加载更新的照片
- 支持选择模式，单选 / 多选批量删除（移入回收站）
- 增量扫描：按**目录指纹**（目录 mtime + 条目数）跳过未变更目录，每 10 分钟的定时扫描在无事发生时只做少量 readdir、**零数据库写入**；外部拷贝进目录的文件自动进相册
- 目录监听（WatchService）：外部拷入 / 删除 / 改名的照片不等定时轮次就进相册；网络盘收不到事件时自动退回定时扫描
- 就地覆盖同名文件不会更新目录 mtime，因此由目录监听、周期性全量核对（默认 12 小时）或挂载页的“全量重扫”兜底
- 缩略图按需生成 + 扫描后预生成（按拍摄时间取最新 N 项，有界队列 + 并发限流）
- 缩略图宽度归一到固定档位，解码失败有负缓存，图片与视频统一由 ffmpeg 生成（详见“说明与限制”）
- 图片格式以**文件魔数**为准（扩展名会说谎：本库 14 个 `.png` 实际是 HEIC），查看原图走 `/api/fs/view`，
  浏览器解不了的 HEIC/TIFF 会自动转成全尺寸 JPEG（原始文件仍可下载）
- 查看器支持视频/音频倍速、视频连播、同名 .srt/.vtt 字幕、播放进度跨设备同步、文件详情、"打开所在目录"

### 拍摄时间取值规则

每行 `media_item` 会记录 `taken_source`，说明这个日期从哪来，前端可据此区分“真实拍摄时间”与“只能拿修改时间凑”。

| kind | 依次尝试 | taken_source |
| --- | --- | --- |
| image | `Exif SubIFD` 的 DateTimeOriginal / DateTimeDigitized → `Exif IFD0` 的 DateTimeOriginal / DateTime → 文件名 → 文件修改时间 | `exif` / `exif0` / `filename` / `mtime` |
| video | MP4/MOV 容器 creation_time → ffprobe → 文件名 → 文件修改时间 | `video` / `ffprobe` / `filename` / `mtime` |

几个踩过的坑：

- **DateTimeOriginal 在 Exif 子目录**，不是 IFD0，必须通过 IFD0 的 ExifIFDPointer(0x8769) 才能取到；只读 IFD0 会漏掉手机照片，只读 SubIFD 会漏掉早期相机只写 `Date/Time` 的照片（本库有 738 张）
- **容器时间是 UTC**，存库前必须换算成本地墙上时间，否则跨时区写入的视频会整批偏移、跨天聚到错误的日期
- **哨兵值**：ffmpeg 拿不到 creation_time 时会写 0 → 1904-01-01，还有 1970-01-01、全 0 等形态；这类值一律不采信（早于 1970-01-03 或晚于今天 +2 天），否则垃圾日期会占满时间线两端
- **文件名推断要保守**：14/17 位连续数字按 `yyyyMMddHHmmss[SSS]` 拆；13 位是毫秒、10 位是秒，且只认紧跟在 `mmexport`、`IMG`、`wx_camera`、`VID`、`Screenshot` 等已知前缀后的数字串（否则相册 id、订单号会被当成日期）；年份早于 1990 或晚于今天直接不采信
- **宽高与方向**：EXIF 的 ExifImageWidth/Height 可能是缩略图尺寸（本库 1655 张被记成 320×240），真实像素优先取 JPEG/PNG/GIF/WebP/HEIF 头与 `PixelXDimension`；Orientation 规范位置在 IFD0
- **ffprobe 兜底**：Matroska/WebM/AVI 等容器 metadata-extractor 读不出日期，走一次 `ffprobe -print_format json`（仅对缺时长的视频执行，不可用时缓存结论不再重试）
- 解析规则升级时递增 `MediaMetadataReader.READER_VERSION`，写入 `media_item.meta_version`；扫描器发现版本落后会重读一次，不需要手动全量重扫

### 分享
- 单文件或目录整包分享，可设置有效期
- 可选 **提取码** 访问
- 分享页支持目录浏览、按目录 zip 打包、媒体在线预览
- 分享管理页提供二维码，便于手机扫码访问

### 安全与运维
- 单用户密码登录（Session），常量时间比较
- 登录失败限流：同一 IP 连续失败 5 次后锁定 5 分钟
- 回收站 / 上传会话定时清理
- OpenAPI 文档：`/swagger-ui.html`

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 25 · Spring Boot 4.2（Spring Framework 7 · Spring JDBC / JdbcClient） |
| 数据库 | SQLite（Hikari pool=4 · WAL · schema.sql 建表，无 ORM） |
| 前端 | Vue 3 · Element Plus · Vite 6 · vue-router · axios · qrcode |
| 媒体 | metadata-extractor（EXIF / 容器元数据）· ffprobe（部分视频容器兜底）· ffmpeg（缩略图生成，必需） |

## 快速开始

### 前置要求

- JDK 25+（pom 以 Java 25 编译，生成的 jar 也需要 JDK 25+ 运行）
- Node.js 20+（构建前端）
- ffmpeg（必需，用于生成所有缩略图：图片缩放与视频封面；未安装则缩略图不可用）

### 本地运行

```bash
# 1. 构建前端（产物输出到 src/main/resources/static）
cd frontend
npm install
npm run build
cd ..

# 2. 构建并启动后端
mvn -DskipTests package
java -jar target/webpan-0.0.1.jar

# 开发时也可以直接运行
mvn spring-boot:run
```

访问 `http://localhost:8080`，默认密码 `admin`（请务必修改）。

数据（SQLite 数据库、缩略图、回收站、上传临时文件）默认保存在用户主目录下的 `.webpan` 文件夹，例如 `C:\Users\liuxi\.webpan`；可通过 `--webpan.data-dir` 覆盖。

首次启动后：

1. 打开「挂载管理」添加服务器上的目录（物理路径 + 虚拟路径 + 是否启用相册）
2. 在「全部文件」中上传 / 浏览文件
3. 相册扫描完成后进入「相册」查看时间线

### 前端开发模式

```bash
cd frontend
npm run dev   # http://localhost:5173，/api 代理到 8080
```

### 服务器常驻运行

Linux 后台运行（可指定数据目录与密码）：

```bash
nohup java -jar webpan-0.0.1.jar \
  --webpan.data-dir=/srv/webpan/data \
  --webpan.auth.password='change-me' > webpan.log 2>&1 &
```

Windows 下可用 `Start-Process -WindowStyle Hidden` 启动，或使用 WinSW / nssm 注册为系统服务。

## 配置项（application.properties / 环境变量）

| 配置 | 默认值 | 说明 |
|---|---|---|
| `webpan.data-dir` | `~/.webpan` | 数据目录（Windows 为 `C:\Users\<用户名>\.webpan`）：SQLite、缩略图、回收站、上传临时文件 |
| `webpan.auth.password` | `admin` | 登录密码（**部署前必须修改**） |
| `webpan.auth.max-failures` | `5` | 连续登录失败多少次后锁定 |
| `webpan.auth.lock-minutes` | `5` | 锁定时长（分钟） |
| `webpan.ffmpeg-path` | `ffmpeg` | ffmpeg 可执行文件路径；留空或不可用时缩略图不可用 |
| `webpan.album-auto-scan` | `true` | 启动时扫描未扫描过的挂载 |
| `webpan.album-periodic-scan` | `true` | 定时增量扫描 |
| `webpan.album-scan-interval-ms` | `600000` | 定时扫描间隔（毫秒，最小 60000） |
| `webpan.album-dir-fingerprint` | `true` | 目录指纹短路；关闭则每轮逐目录比对（仍不重写未变更条目） |
| `webpan.album-full-sweep-minutes` | `720` | 超过该分钟数未做全量核对时，下一轮忽略指纹重新比对 |
| `webpan.album-pregenerate-thumbnails` | `true` | 扫描后预生成缩略图 |
| `webpan.album-pregenerate-limit` | `2000` | 每轮预生成缩略图的条目上限（按拍摄时间取最新，0 表示不预生成） |
| `webpan.thumbnail-concurrency` | `4` | 缩略图并发生成上限 |
| `webpan.thumbnail-cache-max-mb` | `4096` | 缩略图缓存占用上限（MB），超出后整桶淘汰最旧目录；`0` 不限制 |
| `webpan.album-watch` | `true` | 监听挂载目录变更，外部文件不等定时轮次即入相册 |
| `webpan.album-watch-max-dirs` | `20000` | 每个挂载最多监听的目录数（每目录一个 WatchService key） |
| `webpan.recycle-retention-days` | `30` | 回收站保留天数 |
| `webpan.upload-chunk-size` | `4194304` | 分块上传块大小（字节，最小 1MB） |

Spring Boot 支持通过环境变量覆盖，例如 `WEBPAN_AUTH_PASSWORD`、`WEBPAN_DATA_DIR`。

## 目录结构

```
webpan/
├── frontend/                     # Vue 3 + Element Plus 前端
│   └── src/
│       ├── api/                  # axios 封装与 URL 工具
│       ├── components/           # 缩略图、媒体查看器、目录选择器
│       ├── layout/               # 侧边栏布局
│       └── views/                # 登录、文件、相册、挂载、分享、回收站
├── src/main/java/com/liuxy/webpan/
│   ├── album/                    # 相册扫描、媒体索引、目录指纹、定时任务
│   ├── auth/                     # 登录与失败限流、Bearer 令牌
│   ├── common/                   # 异常、全局错误处理、SqlTime（epoch 毫秒时间转换）
│   ├── config/                   # 属性、拦截器注册、schema 启动升级、SQLite 运行回报
│   ├── fs/                       # 文件服务、虚拟路径、内容响应
│   ├── media/                    # 缩略图生成
│   ├── mount/                    # 挂载管理
│   ├── playback/                 # 播放进度
│   ├── recycle/                  # 回收站
│   ├── share/                    # 分享（含公开访问接口）
│   ├── storage/                  # VirtualPathResolver
│   └── upload/                   # 分块上传会话
├── src/main/resources/static/    # 前端构建产物
└── pom.xml
```

## 移动端 / API 客户端接入

### 1. 换取长期令牌（Bearer）

```bash
curl -X POST http://<server>:8080/api/auth/token \
  -H 'Content-Type: application/json' \
  -d '{"password":"<登录密码>","deviceName":"Pixel 8"}'
# => {"token":"...","id":1,"name":"Pixel 8","createdAt":"..."}
```

之后请求带 `Authorization: Bearer <token>`，无需 Session Cookie。

- `GET /api/auth/tokens` 查看已授权设备（不含明文，可看到最后使用时间）
- `DELETE /api/auth/tokens/{id}` 撤销令牌（设备丢失时使用）
- 令牌只保存 SHA-256 哈希，明文仅创建时返回一次；密码错误同样计入登录失败锁定

### 2. 手机相册同步（分块上传）

`POST /api/upload/init` 支持两个可选参数：

| 参数 | 说明 |
|---|---|
| `mtime` | 文件原始修改时间（epoch 毫秒）。complete 落盘后恢复，无 EXIF 的照片/截图在相册时间线中保持原始日期 |
| `dedupe` | `true` 时若目标目录已存在同名同大小文件，返回 `{"duplicate":true,"uploadId":null,"existing":{...}}`，客户端跳过上传 |

流程：`init` → 逐块 `POST /api/upload/chunk?uploadId=&index=`（`Content-Type: application/octet-stream`，每块不超过 4MB）→ `POST /api/upload/complete?uploadId=`。中断后重新 `init` 会返回已上传的 `uploaded` 分块索引，可断点续传。

### 3. 浏览与播放

- 目录/搜索/缩略图/原图接口与网页端一致（见 `/swagger-ui.html`）
- `GET /api/fs/content` 支持 HTTP Range（206），可直接用于视频拖拽播放
- `GET /api/fs/subtitle?path=` 返回视频同目录同名 `.srt/.vtt` 字幕（统一转 WebVTT）
- `GET/POST /api/playback` 读写播放进度（`{path, positionMs, durationMs}`），可做跨设备续播
- `GET /api/album/items` 额外支持 `from`（`YYYY-MM` 或 ISO 时间）锚点、`fromId` 与 `direction=newer` 向上游标
- 建议 App 端使用 HTTPS 域名访问（Android 9+ 默认禁止明文 HTTP）

## 构建与测试

```bash
# 后端单元测试（虚拟路径、登录限流、令牌哈希、媒体类型、扫描器增量/迁移、
# 目录监听、缩略图生成与缓存清理、上下文启动）
mvn test

# 完整打包（前端需已构建到 src/main/resources/static）
mvn -DskipTests package
```

### GraalVM Native Image（可选）

Spring Boot 4.2 的 native image 需要 **GraalVM / Liberica NIK 25**；Windows 另需 Visual Studio Build Tools 与 Windows SDK，
并在 **x64 Native Tools Command Prompt** 中执行（Windows 命令行长度限制）。

```bash
# 前端先构建到 src/main/resources/static
mvn -Pnative -DskipTests native:compile
# 产物：target/webpan（Windows 为 target/webpan.exe）
```

插件版本与 AOT 处理由 `spring-boot-starter-parent` 的 `native` profile 管理（`sqlite-jdbc` 自带 native-image 支持）。
`mvn -Pnative spring-boot:process-aot` 已在本机验证通过；最终编译需要上述 GraalVM 25 工具链。

## 说明与限制

- 挂载目录之间不允许相互嵌套；挂载路径默认不可重命名 / 移动 / 删除。
- SQLite 启用 WAL，连接池 4（单写者仍是 SQLite 自身保证的，这里只是让读查询不必排在写事务后面）。
  以真实库副本做并发压测（扫描器逐目录小事务 + 3 路相册时间线分页）：读请求平均 0.55ms → 0.12ms，
  **最差一次从 199ms → 13.5ms**，吞吐 4.7×，未出现 SQLITE_BUSY。
  备份时请连同 `webpan.db-wal` / `webpan.db-shm` 一起复制，或用
  `sqlite3 webpan.db "VACUUM INTO '备份路径'"`；只拷 `.db` 可能丢掉最近提交。
- 建表由 `src/main/resources/schema.sql` 负责（`spring.sql.init.mode=always`，全部为 `create ... if not exists`，
  对已有库无副作用）；历史版本新增的列由启动期 `SchemaUpgrade` 检查后补齐（SQLite 没有 `alter table ... if not exists`）。
  相册的 `(mount_id, rel_path)` 唯一索引仍由 `MediaIndexMigration` 建立并顺手清理重复行——
  在还含重复行的旧库上直接建唯一索引会失败，所以不能放进启动脚本。
- 拍摄时间的取值规则写在 `MediaMetadataReader`，改规则时递增 `READER_VERSION`；版本号随每条索引存在
  `media_item.meta_version`，扫描器发现版本落后会在下一轮全量核对时重读一次（不需要手动全量重扫，
  增量轮因目录指纹短路也不会触发）。本库 11926 个文件重读一次：冷盘 ~275 秒、缓存热时 8~25 秒，
  之后回到每轮 0.1 秒 / 1 行写入。
- 缩略图缓存存储在 `~/.webpan/thumbnails`。`ThumbnailCacheSweeper` 每天清理一次：超过
  `webpan.thumbnail-cache-max-mb`（默认 4096MB）时按**哈希前缀目录**整桶淘汰最旧的一批（降到上限的 90%），
  顺带删掉超过 30 天的失败标记与超过 60 分钟的残留临时文件。按桶而不是按文件淘汰，是为了让清理
  本身的内存开销只取决于目录桶数（≤256），而不是照片数量；被删的缩略图下次访问时重新生成。
- 缩略图统一由 ffmpeg 生成：视频在 1 秒处抽帧（失败则取第一帧），图片直接解码缩放；EXIF 方向由 ffmpeg
  自动转正（autorotate），扫描时读到的方向仍存档在 `media_item.orientation`。
- 缩略图宽度会归一到 `128 / 240 / 400 / 800 / 1200 / 1600` 六个档位：`?w=96` 与 `?w=128`
  共用同一份缓存，不会出现“每个页面各存一份、各解一次码”。相册网格与扫描预生成统一用 400。
- 解码失败的条目会在 `~/.webpan/thumbnails` 下写 `.fail` 标记，**6 小时**内不再重试。
  否则一个损坏文件或无解码器的 HEIC 会在每次请求时重新走一遍最长 40 秒的 ffmpeg 超时。
  标记只在“确实尝试过解码并失败”时写入（挂载离线、ffmpeg 未安装不算），过期后自动重试一次。
- 图片解码在 ffmpeg 子进程中进行，JVM 堆内存不随图片尺寸增长；`thumbnail-concurrency=4`
  限制的是同时运行的 ffmpeg 进程数，几张超大照片也不会把堆打满。
- **扩展名不等于真实格式**。本库 9800 张图片里有 62 张名字与实际内容不符（14 个 `.png` 是 HEIC、
  16 个 `.jpg` 是 PNG、18 个 `.jpg` 是 WebP…，多为扫描/导出工具写的）。因此：
  扫描时按魔数写 `media_item.mime_type`（`MediaTypes.sniffMime`），
  查看原图走 `GET /api/fs/view?path=`：魔数判为浏览器可解（jpeg/png/gif/webp/bmp/avif/ico）就原样输出
  并带正确 `Content-Type`；HEIC/HEIF/TIFF 这类 Chromium / Firefox 解不了的（Safari 可以）
  交给 ffmpeg 全尺寸转码（`thumbnail?w=0` 档，上限 4096 宽），下载仍走 `/api/fs/content` 拿原文件。
  响应带 `ETag`（文件名+大小+修改时间）与 10 分钟 `max-age`，文件被替换后最多 10 分钟就能看到新内容。
  共约 361 个条目（347 个 heic + 14 个假 png）以前点开原图就是一片空白。
- 扫描以目录为单位决策，依赖“目录内新增/删除/改名会更新目录自身 mtime”这一文件系统语义；
  **就地覆盖同名文件**靠目录监听（本地磁盘会收到 `ENTRY_MODIFY`）或周期性全量核对发现。FAT/exFAT 的时间粒度为 2 秒，
  因此刚被改过的目录（默认 20 分钟内）不会走指纹短路，避免同一时间单位内的变更被永久漏掉。若挂载在不能可靠更新
  目录 mtime 的网络共享上，可设 `webpan.album-dir-fingerprint=false`。
- 目录监听（`webpan.album-watch`）只是提蝶手段而非正确性依赖：事件溢出、目录数超出
  `webpan.album-watch-max-dirs`、或网络盘根本不投递事件时，均由定时扫描纠正；
  监听线程事件按目录归并，一次拷入上千个文件只会触发所属目录的一次重新比对。
- `media_dir_state` 表存放目录指纹（每个目录一行），数量约为媒体条目数的 1%-3%；删除或改路径挂载会一并清理。
- 分享提取码通过查询参数传递（便于 `<img>` / `<video>` 标签直接访问），请勿在不可信网络中明文传输。
- 使用 JDK 24+ 运行时，`sqlite-jdbc` 加载本地库会触发 JNI 受限方法警告（JEP 472）。打包后的 jar 已在
  MANIFEST 中声明 `Enable-Native-Access: ALL-UNNAMED`，`java -jar` 不再提示；用 IDEA 直接运行
  `WebpanApplication` 时，请在 Run Configuration 的 VM options 里加 `--enable-native-access=ALL-UNNAMED`
  （`mvn spring-boot:run` 已通过插件参数配置）。

---
name: cleanyourtv-cn
description: 把 CleanYourTV 电视桌面装到 Android TV / Google TV / 国产电视上，并逐项验证是否正常运行。用户提到「电视桌面」「换桌面」「去广告」「去膨胀」「debloat」「CleanYourTV」「adb 装电视」「电视太卡」「家里电视广告多」，或要求检查某个电视能不能装这个桌面时使用。自动判断电视的 Android 版本选对构建参数，装完给出一份通过/警告/失败清单。只安装和验证，不停用任何系统包。
---

# CleanYourTV 中文技能包

把 [CleanYourTV](https://github.com/Gathin23/cleanyourtv) 桌面装到电视上，并核对它是否真的跑起来了。全程只用 adb，不 root、不刷机、不卸载任何东西。

这个包是中文本地化分支的一部分（[symi-daguo/cleanyourtv](https://github.com/symi-daguo/cleanyourtv)），额外支持 **Android 6.0 起的老电视**（上游只支持 Android 8.0+）。

## 直接发给客户的一段话

客户把下面这段连同链接一起转给他的智能体就行，括号里的内容按他家的实际情况改：

```
请读这个技能说明，然后照它把我家电视的桌面换掉：
https://cdn.jsdelivr.net/gh/symi-daguo/cleanyourtv@main/skills/cleanyourtv-cn/SKILL.md

电视 IP：192.168.1.50
（想要照片背景就加一行）照片在：/Users/xxx/Pictures/家庭照片

电脑上已经装好 adb，电视和电脑在同一个 Wi-Fi。
你需要我动手的地方只有两处：电视弹出「允许调试」时我点允许；装完我按一次 Home 键选「始终」。
其余你按说明自动完成，做完告诉我结果。
```

就这么长。不要给客户贴整份 SKILL.md —— 他要转的是这句话，说明文档由智能体自己去读。

### 如果发现拿到的包不是最新的

jsdelivr 对 `@main` 有缓存，而且对 `.apk` 这种大文件尤其顽固：实测两轮 purge 之后 min26 仍然返回上一版，
同一时刻用固定 commit 地址去拉就是新的。**遇到"文档说 579 KB、实际下下来大小不对"，用 commit 地址**：

```
https://cdn.jsdelivr.net/gh/symi-daguo/cleanyourtv@<commit>/skills/cleanyourtv-cn/dist/cleanyourtv-cn-min26.apk
```

`<commit>` 换成仓库当前的 commit sha（`b0f64bdc6bad` 这一版两个包的校验值是
`146bd95c…` 和 `a9e8fab3…`）。commit 地址不可变，永远不会命中旧缓存。

## 发给客户的链接

**把这个地址给客户的智能体**，它读完就能照着做：

```
https://cdn.jsdelivr.net/gh/symi-daguo/cleanyourtv@main/skills/cleanyourtv-cn/SKILL.md
```

它的 GitHub 原地址是（内容完全一致，可自行核对）：

```
https://github.com/symi-daguo/cleanyourtv/blob/main/skills/cleanyourtv-cn/SKILL.md
```

**jsdelivr 是什么**：GitHub 仓库的公共 CDN，域名 `cdn.jsdelivr.net`，Vue、Bootstrap 这类开源项目都在用它分发文件。它不托管、不改写内容，只是把公开仓库的文件缓存到各地节点 —— 地址里的 `gh/<用户>/<仓库>@<分支>` 就是"来自 GitHub 的这个仓库"。两串地址打开是同一份文件，客户如果介意域名，让他用上面那串 GitHub 的核对一下即可。

之所以默认给 CDN 那串：GitHub 在国内常被阻断（见下表），客户直接 fetch 会卡住。

**为什么不是 GitHub 的地址**。在这台机器上实测（2026-10-26）：

| 地址 | 结果 |
|---|---|
| `github.com` | TCP 连上，TLS 握手 **10 秒超时** |
| `raw.githubusercontent.com` | TCP 连上，TLS 握手 **10 秒超时** |
| `api.github.com` | 200，1.1 秒 |
| `cdn.jsdelivr.net` | 200，1.9 秒 |

前两个不是 DNS 解析不出来，是 TCP 通了、握手被掐 —— 这类阻断在国内网络上很常见。`api.github.com`
能通是因为它没被拦，但它是 API 接口，不是给智能体直接读的文件。jsdelivr 是 GitHub 仓库的公共 CDN
镜像，格式是 `cdn.jsdelivr.net/gh/<用户>/<仓库>@<引用>/<路径>`，内容和仓库完全一致。

所以 `github.com/.../blob/...` 这种网页地址在有代理的机器上也能用，但让客户的智能体去 fetch 时，
走 raw 或 github.com 都有较大概率失败；jsdelivr 是稳的那条。

配套的东西也在这条通道上：

| 要什么 | 地址 |
|---|---|
| 本说明 | `.../skills/cleanyourtv-cn/SKILL.md` |
| 四个脚本 | `.../skills/cleanyourtv-cn/scripts/{install,verify,set-wallpaper,uninstall}.sh` |
| 现成 APK | `.../skills/cleanyourtv-cn/dist/cleanyourtv-cn-{min26,min23}.apk`（install.sh 自己会下） |

客户只需要装好 adb 并把电视连上，不用 clone 仓库、不用 JDK。脚本会自动下载包；**只有下载和本地构建都失败时**才需要仓库。

### 客户那边卡住时，让他把这些发回来

不要只说"装不上"。按下面抄，一眼就能定位：

```bash
# 1. 电视是什么
adb shell getprop ro.product.model
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.release

# 2. 连得上吗
adb devices

# 3. 装的时候报什么
bash install.sh <电视IP> 2>&1 | tail -30

# 4. 跑起来了吗
bash verify.sh <电视IP>
```

四条输出贴过来，基本能判断是连不上、装不上、还是装上了没跑起来。

## 版本基线

基于上游 **v3.5.0**（`versionCode 14` / `versionName 3.5`）重建，保留了官方仍然没有的部分：

| 本分支提供 | 原因 |
|---|---|
| `-PlauncherMinSdk=23` 的 Android 6.0 包 | 官方最低 Android 8.0 |
| 包内 5 张背景图（`src/min23/assets`） | 外部存储被裁掉的机器推不进照片 |
| `wallpaper_motion` 动态背景 | 官方没有 |
| **`video_wallpaper` 视频背景** | 官方没有 |
| **`screensaver_video` 待机屏视频** | 官方没有 |
| `tile_opacity` 卡片半透明 | 官方没有 |
| 按使用频率排序 | 官方没有 |

官方已经有的（`dock_band`、`ambient_glow`、`power_on_home`、换图间隔容差、`dock_opacity`、v3.4/v3.5 新增的键）一律用官方的。

> 视频背景这个功能，官方**没有**；GitHub 上 `anouarzerdeb/android-tv-custom-launcher` 是同一个上游仓库的 fork，
> 第一个做出了「上传视频当桌面背景」。本分支把它的做法收进来，并按本分支的方式重写：键放在 `config.xml`，
> 片源目录外部存储优先、没有外部存储时用应用自己的私有目录。

## 先确认三件事

1. **电视和电脑在同一局域网**，电视的「网络调试 / ADB 调试」已打开（通常在 设置 → 关于 → 连点版本号进开发者选项）。
2. **电视上会弹「允许 USB 调试」**，用遥控器点允许。没点过就会卡在 `unauthorized`。
3. **电脑上有 adb**（Android SDK Platform-Tools）。**不需要 JDK，也不需要 Android SDK** —— 只有走到「本地构建」那一步才需要。

## 三条命令

```bash
# 1. 安装并启动（先下现成的包，装不上才本地构建）
skills/cleanyourtv-cn/scripts/install.sh 192.168.1.50

# 2. 逐项验证，给出通过/警告/失败清单
skills/cleanyourtv-cn/scripts/verify.sh 192.168.1.50

# 3. 卸载，回到原状
skills/cleanyourtv-cn/scripts/uninstall.sh 192.168.1.50
```

### install.sh 的顺序（不要倒过来）

**先下载，再考虑构建。** 客户和自己的智能体都不该为了装一个 500 KB 的桌面去装 JDK、拉 Android SDK、等 Gradle 跑几分钟。

| 顺序 | 做什么 | 什么时候往下走 |
|---|---|---|
| 1 | 读电视的 SDK，决定要 `min26` 还是 `min23` 包 | — |
| 2 | 从 release 下载**已经编好、验证过**的 APK，直接装 | 下载失败，或这台机器装不上 |
| 3 | 本地按这台电视的 SDK 重新构建，再装 | 只有走到这里才需要 JDK 17/21 |
| 4 | 还是不行就停手，如实说清是哪一类失败 | — |

| 电视的 SDK | 下哪个包 | 对应构建 |
|---|---|---|
| ≥ 26（Android 8.0+） | `cleanyourtv-cn-min26.apk`，579 KB | 默认 `minSdk 26` |
| 23–25（Android 6.0–7.1） | `cleanyourtv-cn-min23.apk`，1283 KB | `-PlauncherMinSdk=<SDK>` + `coreLibraryDesugaring` |
| < 23 | 不下载 | 直接拒绝，这个桌面编不出来 |

下载缓存在 `~/.cache/cleanyourtv/`，同一台机器第二次装不再重新下。GitHub 慢的时候可以换镜像：`CLEANYOURTV_APK_URL=<你的镜像地址>`。

只有这三种情况会跳过下载、直接构建：加 `--build`、加 `--apk <路径>`、或者电视版本特殊到现成包装不上。**不要为了「保险」默认加 `--build`** —— 那是把客户当成了构建机。

## 录制演示素材

`demo-material/` 里有一份现成的说明和脚本（**不进代码仓库**，仓库根目录的 `.gitignore` 已排除）：

```bash
demo-material/record-demo.sh <电视IP>
```

它会装最新的包、授权使用统计、截 4 张图、录 30 秒桌面动态，并打印帧时间和内存。

## 把照片做成会动的桌面背景

### 需要客户提供什么

**只要一个路径** —— 照片放在哪个文件夹。其它都不用问：

```
客户：照片在 /Users/daguo/Pictures/家庭照片
你：  ./skills/cleanyourtv-cn/scripts/set-wallpaper.sh /Users/daguo/Pictures/家庭照片 192.168.1.50 --minutes 30
```

脚本自己会数够不够、裁尺寸、压体积、推上去、重启桌面。要换图就再跑一次同一条命令，它会先清掉旧的那批。

问一句就够：「照片在哪个文件夹？」不要追加分辨率、格式、张数 —— 这些都归脚本管。客户手机里的照片常见是 HEIC，脚本也认。

一条命令，照片目录直接给，剩下的自动做：

```bash
skills/cleanyourtv-cn/scripts/set-wallpaper.sh ~/Pictures/家庭照片 192.168.1.50 --minutes 1
```

它依次做这些事：

| 步骤 | 做什么 |
|---|---|
| 压缩 | 每张裁成 1920×1080、压到 300 KB 以内（HEIC 也认，ffmpeg 优先，macOS 回退 sips） |
| 写配置 | 卡片半透明、关掉第一行底板、开动态推拉、关掉光晕（见下表） |
| 推送 | 先清旧图再推，避免换了照片还轮出上一批 |
| 重启 | 停掉桌面再拉起，立刻看到新背景 |

换图时有 0.2 秒淡出、0.36 秒淡入，不是硬切。动态平移在淡入淡出期间暂停，结束从新图重新开始。

参数：

```bash
--minutes 1        # 几分钟换一张，默认 30
--dim 40           # 背景再压暗多少（0-90），照片亮就调高，白字才看得清
--tile-opacity 45  # 卡片透明度，0-100，45 就能透出照片
--captions         # 在右上角显示图片文件名（默认不显示）
--off              # 撤掉背景，回到纯色
```

### 为什么默认带这四个键

| 键 | 值 | 不设会怎样 |
|---|---|---|
| `tile_opacity` | 45 | 卡片是实心深灰，照片被一格一格盖住 |
| `dock_band` | `false` | 第一行图标外面有条固定底板，焦点移到下面几行它不动，很容易被当成"焦点框卡住了" |
| `wallpaper_motion` | `true` | 静态照片像卡住的画面；开了之后 20 秒一轮缓慢平移加轻微推拉 |
| `ambient_glow` | `false` | 聚焦应用的光晕糊在照片上，图标是绿色时整张照片泛绿 |

### 照片怎么准备

- 至少 10 张，一分钟一张的话十分钟内不重复
- 单张压到 300 KB 以内；桌面一次只解码一张，超过 4K 的图直接不显示
- 文件名随便，`shuffle` 模式不看名字

### 海信 VIDAA 这类机器

`/sdcard` 是个指向不存在挂载点的符号链接，应用建不出外部目录，照片推不进去，配置也一样。这类机器只能用 **min23 包里自带的那 5 张图**（`src/min23/assets/wallpapers/`），它们自己按一分钟轮换、自带动态效果，但换不了图。

`set-wallpaper.sh` 会先探测外部存储，遇到这种机器直接说明原因，不会推一屏错误。

## 把视频做成桌面背景

桌面背景可以是一段循环播放的视频，也可以是照片——**两个可以同时用**：照片铺底，视频层盖在上面。

**片源放哪里**

| 机器 | 目录 |
|---|---|
| 普通电视（外部存储正常） | 主题文件夹下的 `videos/`，和 `config.json`、`wallpapers/` 放在一起 |
| 海信 VIDAA 这类（外部存储被裁掉） | 应用私有目录 `/data/data/com.gathin.tvhome/files/videos/` |
| 小米盒子这类（外部存储正常，adb 非 root） | `/sdcard/Android/data/com.gathin.tvhome/files/videos/` |

**放进私有目录（海信这类机器）**

```bash
adb push 风景.mp4 /data/local/tmp/
adb shell "mkdir -p /data/data/com.gathin.tvhome/files/videos"
adb shell "cp /data/local/tmp/风景.mp4 /data/data/com.gathin.tvhome/files/videos/"
```

**支持的格式**：`.mp4` `.webm` `.mkv` `.m4v`，单个不超过 400 MB。静音播放，循环，不会和外放串音。
1080p 的片源直接放就能播——显示芯片自己完成缩放，分辨率不影响流畅度（瓶颈从来不在分辨率）。

**现成的海洋片源：一条命令拿好**

`scripts/fetch-videos.sh` 从 Mixkit 的免费素材库取四支海洋片（黄蝴蝶鱼群游过珊瑚礁、开阔水域鱼群、
繁忙珊瑚礁、热带鱼穿梭珊瑚），按下面的规格转好；`scripts/push-videos.sh` 推上电视并重启桌面：

```bash
bash skills/cleanyourtv-cn/scripts/fetch-videos.sh 片源目录
bash skills/cleanyourtv-cn/scripts/push-videos.sh <电视IP> 片源目录
```

Mixkit 的许可覆盖个人与商用，但不允许再分发原始文件，所以脚本是从源头下载、不在仓库里带文件。

**卡顿的真凶不是片源，是渲染通道**（在海信 VIDAA 上实测，maxim 芯片，Android 6.0）：

第一版用的是 `TextureView`——每一帧视频都要作为纹理交给 GPU，再由应用窗口合成。这块板子的 GPU
绑定视频纹理**每几帧就失败一次**（日志里 3 分钟刷了 90 条 `GLConsumer: bindTextureImage: GL error 0x500`），
每次失败卡一帧：30fps 的片源只能跑出 21.8fps，帧节奏忽快忽慢，怎么换片源都没用。

现在的版本换成了 `SurfaceView` 硬件直通：解码器的输出直接交给显示芯片合成（SurfaceFlinger 里这一层
走的是 `HWC` 路径），GPU 完全不碰视频帧，应用窗口照常画自己的图标和时钟，互不抢帧。换完之后：

| 片源规格 | 观感 |
|---|---|
| 720p / 30fps / 原速（鱼游得快） | 画面流畅但鱼窜得太快，看着晃眼 |
| **720p / 30fps / 放慢 3x（当前默认）** | **流畅，鱼是缓游，能长看** |
| 720p / 15fps / 放慢 3x | 也流畅，帧率更低更省，两者都可以 |

**播放失败的处理借鉴了 Aerial（HaloTV 的底子）在真机上踩出来的策略**：解码偶发失败时**先重试同一支片**，
连续 3 次才轮换到下一支、6 次才回退到静态图；失败期间把静态照片立刻显示回来，不留黑屏。
这修的是海信 VIDAA MTK9652 上「解码失败后黑屏几秒、每失败一次就永久少一支片」的问题。
静态图在视频起播后只是隐藏视图（不是释放位图），多占约 3-4 MB 换一个即时兜底——实测 3 分钟内存
27.5 MB 且完全平稳。

`fetch-videos.sh` 默认就是 `SLOW=3.0 FPS=30`：把素材放慢到三分之一、按电视管线习惯的标准 30 帧率交付。
这个规格是水族馆屏保的原理——移动慢，帧率稳，怎么长看都不晃。

**两种设备两种渲染路径，不用你操心，但要知道原理**：

| 设备 | 路径 | 原因 |
|---|---|---|
| 海信 VIDAA（maxim，Android 6） | SurfaceView 硬件直通 | 它的 GPU 绑定视频纹理每几帧失败一次，只能走硬件合成 |
| 小米盒子（Amlogic，Android 9） | TextureView | MIUI 的窗口不透明，会挡住 SurfaceView 背后的画面；而它的 GPU 走纹理反而满帧 |

默认走 SurfaceView；在小米这类机器上把主题 `config.json` 里写 `"video_textureview": true` 就切换。
小米盒子的实测：**29.7 fps 满帧、0 掉帧、95% 帧时间 7 ms**——比海信还顺。

**文字颜色跟着壁纸走（`text_color_auto`，默认关）**

换了浅色海报或亮照片当壁纸时，白色文字会糊掉。打开 `text_color_auto` 后，桌面每换一张图就按 16×16 网格
采样一次亮度（Rec.601 luma，256 次采样，毫秒级），亮度 ≥130 用深色字（22,28,34），否则用白字。
只影响日期和日期下方那条分隔线——dock 和应用图标坐在自己的卡片上，保持主题配色。

有外部存储的机器：`config.json` 写 `{"text_color_auto": true}`，不用重装。

**3D 动物主题：把一只猫过成完整的一天（预渲染视频，可复用到其他动物）**

不在电视上跑 3D 引擎（Filament 要 2–4MB 库 + GPU 蒙皮，海信 GL 驱动本来就抛 0x500）。
**在工作站用 Blender 渲染成 1080p 循环视频，走现有视频壁纸播放**——电视只吃一个它本来就有的解码器。

### 资源与授权（商用安全）

**Vuena「free-low-poly-animals-cc0」** — `https://github.com/Vuena/free-low-poly-animals-cc0`
许可证 **CC0 1.0 Universal（公有领域）**：放弃全部著作权，**可商用、可修改、免署名**。
仓库内含 CC0 原文（本项目另存 `assets/animal/LICENSE-CC0-vuena.txt`）。cat / fox / owl 三个 GLB + FBX。

模型规格：约 9,600 面、**2048px painted albedo + ORM（嵌在 GLB 里）**、19 骨骼、
**12 个 30fps 动作**（原地、1 单位 = 1 米、身长约 0.4 米）、**眨眼骨 + 下颚 Jaw 骨**。

> 早前试的 Quaternius Animal Pack 同为 CC0，但**无贴图、无眼、只有 1 个 idle**，渲染出来是会动的白模，
> 不合格。**"免费"不等于"能用"——必须看有没有贴图和动作库。**

### 12 个动作 → 猫的一天

| 动作 | 帧 | 用在哪 |
|---|---|---|
| sleep | 72 | 睡着开场 |
| idle | 48 | 醒来 |
| call | 38 | 喵喵叫讨食 |
| walk | 19 | 走向食盆 |
| eat | 72 | 吃东西 |
| sit | 48 | 坐着 |
| idle_alt | 58 | 换姿势/舔毛 |
| walk | 19 | 走开 |
| jump | 32 | 跳上跳下 |
| attack | 29 | **扑玩具**（不当攻击用） |
| run | 13 | 追跑 |
| sit | 48 | 收尾回睡 |

合计 **496 帧 = 16.5 秒**，长到看不出循环。`hit` / `death` 故意不用——家庭电视不需要。

### 完整流程（换动物只改一个参数）

```bash
# 1) 取模型（942 KB，贴图已嵌入）
curl -L -o cat.glb https://raw.githubusercontent.com/Vuena/free-low-poly-animals-cc0/main/GLB/animal_cat.glb
#    fox  -> animal_fox.glb      owl -> animal_owl.glb

# 2) 渲染 12 段（EEVEE，496 帧约 18 分钟）
Blender --background --python skills/cleanyourtv-cn/scripts/render-animal-day.py -- \
  --glb cat.glb --out /tmp/catday

# 3) 拼接（每段保留自己的时长，动作切换才像"它自己想换姿势"）
#    用 Python 调 ffmpeg 生成 concat 表达式，见脚本末尾注释

# 4) 推到电视
bash skills/cleanyourtv-cn/scripts/push-videos.sh <电视IP> /tmp/catday/cat-day.mp4
```

### 场景（"家的温馨"由这些堆出来）

木纹地板（Noise 驱动色差）、墙、**窗户（发光面 + 窗框 + 两侧窗帘）**、**书架 + 一排彩色书**、
**地灯（杆 + 发光球）**、绿植、地上的小球。三点光：窗侧暖主光、相机侧冷补光、暖轮廓光。
55mm f/2.0，猫在画面中下部，右上是留白。

### 六个坑（每一个都烧掉一次渲染）

1. **GLB 会额外导入一个 `Icosphere` 和第二级 `LOD1`** —— 不删掉，相机就对错目标
2. **贴图嵌在 GLB 里**，所以渲染出黑猫 = 贴图没加载，**不是**灯光问题
3. **`.blend` 自带 `resolution_percentage = 50`** —— 设了 1920 也只会输出 960×540
4. **Quaternius 的模型是 5.7 单位长（≈5.7 米）**，按小模型配光会渲染出纯黑剪影；Vuena 是 1 单位 = 1 米
5. **窗户发光强度**：3.2 会过曝成一团白，0.9 变成磨砂玻璃，**2.2** 才像外面有太阳
6. **书架和书要共用同一 z 底面**，否则书会悬空 40cm

### 在设置里指定用哪只（`video_file`）

预渲染视频是"固定内容"，所以"换品种"= **换视频文件**。`config.xml` 的 `video_file` 填文件名即可钉死：

```xml
<string name="video_file" translatable="false">cat-day.mp4</string>
```

- **留空**：保持原逻辑，`videos/` 目录里所有片子轮换
- **填名字**：只播这一个（名字对不上就退回轮换，不会黑屏）

有外部存储的机器改 `config.json` 更省事：`{"video_file": "cat-day-black.mp4"}`，不用重装。

配合 `--variant` 就能出多只：

```bash
Blender --background --python render-animal-day.py -- --glb cat.glb --variant black --out /tmp/catblack
# tabby（原色）/ grey / black / white / ginger / cream
```

推上去之后在配置里选文件名即可。变体是在 shader 里对 albedo 做色相/饱和度/明度调整——
花纹保留、颜色改变，不用手绘贴图。

### 走动：动画是原地的，位移要自己驱动

Vuena 这套动画**全部是原地动画**（实测 walk/run 的 dx=dy=0，这是游戏资产的常规做法）。
只播 walk 就是"原地踏步"，看上去没有交互。脚本里把两件事拆开：

- **骨骼动画**照常循环（给 fcurve 加 CYCLES 修改器）
- **root 位移**单独给 armature 的 location 打线性关键帧，从 x0 走到 x1
- **朝向**转到行进方向（`rotation_euler.z = ±90°`）

动线：`0 → -0.72`（去左边食盆）→ 吃 → `-0.72 → -0.18`（溜达回来）→ 坐 → `-0.18 → 0.62`（去右边玩具）
→ 跳 → 扑 → `0.62 → 0.10`（跑回中间）。**位移限制在 ±0.75 米内**——可见地板约 2.4 米宽，
第一次给到 -1.25 米，猫直接走出画面了。

### 成品与验证

`assets/animal/cat-day-1080p.mp4`（1.45 MB / 597 帧 / 19.9 秒 / 13 段）。
海信实测：**25.0 MB**、0 崩溃、0 视频错误。

**位置量化**（从成片抽帧，按猫的橙色像素重心算）：
`1s → x=52%（居中坐下）`、`6s → x=37%（正走向左边）`、`9s → 50%`、`17s → 50%`。
**居中达标，走动确认。**

> **海信的一个坑**：连续 `am force-stop` + 快速重启桌面若干次之后，视频层会变成纯色不显示，
> 日志刷 `GLConsumer: bindTextureImage: clearing GL error 0x500`，但**这跟视频文件无关**——
> 同一条能播的视频也黑。`adb reboot` 后立即恢复。GL 0x500 平时也一直有（约 54 条/14 秒），
> 是海信的常态警告，不是故障判据。

### 边界

这是"可爱 3D"，不是照片级写实。要毛发质感得换高模 + 毛发系统，渲染从 18 分钟涨到几小时。

**活的池塘背景（`pond_wallpaper`，默认关；两种主题）**

不是播放视频，也不是跑 WebView，而是**用代码逐帧画**。两种主题：

| `pond_theme` | 画面 |
|---|---|
| `pond`（默认） | 暖色浅水池塘：阳光柱斜射、焦散光斑、锦鲤/金鱼/神仙鱼/幼鱼、荷叶、气泡 |
| `deep` | 冷色深海黄昏：蓝色光柱、发光水母（伞体脉动+触须）、浮游光点、气泡 |

为了让画面"细腻"而不是一堆扁平色块，做了这些分层：

- **三层景深**：鱼按远近分 0.55/0.77/1.0 三档，远的更小更暗更慢，并且往水色里混色
- **脊柱行波**：鱼身用两段贝塞尔 + 正弦沿脊柱传播（骨骼链的效果，代价是一个 sin）
- **径向明暗**：鱼背深、鱼腹浅，才有圆润感而不是叶子形
- **光柱 / 焦散 / 水面波光**三层叠加，各自不同周期，看不出重复
- **前景气泡 + 浮游生物**：水永远不会空
- **水草**：11 丛双叶草，每帧按正弦摆尖（池塘主题）
- **燕尾**：尾鳍是两片带缺口的叶，不是实心三角，游动时有丝绸感
- **侧线**：从鳃到尾柄一道淡线，扁平填充立刻有了鱼身的体积感

开销：纯几何，无位图、无解码器、无音频，APK 只增 ~5KB。实测海信 1080p **29.2MB 且完全平稳**
（T+40s 到 T+200s 曲线 27.9/29.2/29.2/29.2/29.2）；小米盒子 60.3MB。

> **性能红线**：鱼的明暗和水母的辉光用的是 RadialGradient，**必须按尺寸分桶缓存**。
> 早期版本在 draw 循环里 new，10 条鱼 × 30fps = 每秒 300 个 shader，GC 追不上，
> 设备稳定在 65MB；缓存后降到 29MB。改这段务必先跑 3 分钟内存曲线。撒食只绑**方向键**（确认键打开应用、菜单键弹图标菜单，都实测冲突过）。

**小米 / MIUI 电视：每次重启后要重跑一次**

MIUI 固件在每次开机时会做三件事：把自带桌面 `com.mitv.tvhome` 重新启用、把 HDMI-CEC 重新打开、丢掉
无障碍绑定。结果是重启后原生桌面又抢回 Home，CEC 一开盒子会每 2 秒宣称自己是活动源（把电视输入抢来抢去、
音频啪啪响）。一条命令全部复位，可重复执行：

```bash
bash skills/cleanyourtv-cn/scripts/claim-home-xiaomi.sh <电视IP>
```

这是固件行为，无法一次性杜绝——写进开机流程（或用它的自动化）最省事。

**可调的键**（在 `launcher/app/src/main/res/values/config.xml`，或主题的 `config.json` 里覆盖同名项）

| 键 | 默认 | 作用 |
|---|---|---|
| `video_wallpaper` | true | 桌面用视频当背景 |
| `screensaver_video` | true | 待机屏（时钟）下面也放视频 |
| `video_dim` | 0 | 视频压暗多少，0-90，网格文字看不清时调它 |
| `video_rotation_minutes` | 5 | 一段视频播多久换下一段（随机换） |

**没有视频时不会有任何开销**：找不到片源就不挂这一层，桌面还是原来的照片。视频起播后，底下的静态照片
会被自动释放——视频完全盖住了照片，再让它占着一份解码位图只是浪费，实测这一步省下约 3 MB。

**实测（海信 VIDAA，1920×1080，maxim 芯片，SurfaceView + 30fps 片源、放慢 3x）**

| | 静态照片背景 | 视频背景 |
|---|---|---|
| 内存 | 28.2 MB | **26.5 MB**（比 TextureView 时代又省了约 3 MB） |
| 应用窗口帧时间 95% | 11 ms | 11 ms |
| 崩溃 | 0 | 0 |

视频层走硬件合成，不占应用的渲染预算，所以窗口帧时间和纯静态图持平。内存反而比照片略低——
照片的位图在视频起播后就释放了，留下的只有解码器自己的缓冲。应用切到前台时解码器立刻让路，
不会占着电视的解码资源。

## 老电视上的性能实测

在**海信 VIDAA（maxim 芯片，Android 6）**上测过一组数，判断"卡不卡"时可以直接对照：

| 项目 | 数值 | 说明 |
|---|---|---|
| 屏幕刷新率 | 60 Hz | 1280×800 |
| 壁纸动画帧时间（95%） | **13 ms** | 60fps 的预算是 16.7 ms |
| 掉帧率 | **1.6%** | |
| 内存占用 | **24 MB** | |
| 崩溃 | 0 | |
| APK 体积 | min26 **579 KB** / min23 **1283 KB** | min23 大是因为带了 java.time 与 lambda 的脱敏库 |

**这台机器有一个改不掉的毛病**：帧时间线上每约 11 帧就有一次 **133 ms** 的空洞。实测**把我们的动画整个关掉，这个空洞照样在**，
所以它来自这颗 maxim 芯片和海信系统本身，不是背景动画造成的。壁纸能做到的只是让空洞看不出来 —— 位移小到一帧 0.2 像素。

三条经验：

- **动画必须由真实时钟驱动**，不能用 animator 的 fraction。这台机器每 11 帧停 133 ms，用 fraction 画面就是「停住再跳一下」，
  用时钟算位置就只是「跳一下」，眼睛不会当成卡顿。
- **路径必须是曲线，不能是折线**。折线的拐角方向突变，看上去就是抖动；二次贝塞尔没有尖角。
- **不要在平移之上再叠缩放呼吸**。全屏图片放大 3%，等于每个像素同时挪动，实测占了画面变化量的四分之三。

如果客户反馈"卡"，先问清是**看壁纸时卡**还是**按遥控器时卡**，这两种的成因完全不同。

## 应用按使用习惯排序

桌面默认按字母排。装一次授权后，它会读系统自己的使用统计，把**用得最多的排在前面**，最常用的 4 个还会自动占住底部那一行（因为这台电视通常没装 Netflix/YouTube，空槽位本来就会拿前排应用补）。

```bash
adb shell appops set com.gathin.tvhome GET_USAGE_STATS allow
```

- 只读本机已有的统计，**不联网、不上传**
- 没有这个授权时，完全退回字母序，和原来一样
- 按最近 30 天的前台时长排；手动拖过顺序的应用仍然优先（拖过的不会被频率覆盖）
- 安卓的「设置 → 应用 → 特殊权限 → 使用情况访问」里也能开，但电视上这条路常常被裁掉，用上面的命令最省事

## 进 app 后暂停，回到桌面接着走

- 进了别的 app，轮播**暂停**，那段时间不计入间隔
- 回到桌面，从暂停处继续，不会因为离开太久而立刻换图
- 动态平移也是从暂停的位置继续，不会跳回起点

看照片的人不会觉得"每次回来都从头开始"。

## 中英文在哪里设置

**桌面没有应用内的语言开关**，这是设计如此。语言由系统决定，分两种情况：

| 电视系统 | 怎么切语言 | 命令 |
|---|---|---|
| **Android 13+**（SDK ≥ 33） | 可以只给这个桌面单独设语言 | `adb shell cmd locale set-app-locales com.gathin.tvhome --locales zh-CN` |
| **Android 12 及以下** | 只能改系统语言，桌面跟着走 | 电视 设置 → 系统 → 语言，选「简体中文」 |

国内电视出厂系统语言基本都是 `zh-CN`，所以默认就是中文界面，不用额外操作。`install.sh` 在 Android 13+ 上会自动把应用语言设成 `zh-CN`；低版本只提示，不强行改系统设置。

想切回英文：把 `zh-CN` 换成 `en`（Android 13+），或把系统语言改成 English。

`verify.sh` 的第 5 项就是查这个：SDK ≥ 33 查 per-app 语言，以下查系统语言。

## 开机自启与第一次 Home 选择

**开机自己回到桌面**

桌面有个 `power_on_home` 键：开机后趁没人动遥控器，把前台抢回来。不少电视开机会自己跳到 Live TV 或推荐页，没这个键就得每次手动按一次 Home。`set-wallpaper.sh` 写配置时默认带上。

**第一次按 Home 会弹选择框**

装好后遥控器按 Home，系统会问「用哪个桌面」。这一步只能这样，因为 Android 的默认桌面是系统设置里的东西：

`install.sh` 会在 Android 8.0 及以上尝试 `cmd package set-home-activity`，**但这不保证成功**：有的电视把 `systemui` 或自家桌面注册成 HOME 且 `isDefault=true`，命令返回 `Success`、按 Home 还是回原厂（实测中兴 ZXV10 就是这样）。

所以脚本最后会让你**按一次 Home 键确认**，按结果分三种：

| 现象 | 说明 |
|---|---|
| 回到本桌面 | 已生效，完成 |
| 回到原厂桌面 / 弹选择框 | 在框里选本应用并勾**「始终」**；没有勾选项就去 设置 → 应用 → 默认应用 → 主屏幕 |
| Android 6.0 – 7.1 | 没有命令行可用，只能走上面第二种 |

没勾「始终」的话，以后每次按 Home 都会问一遍。

## 「装好了」的标准

`verify.sh` 全绿才算通过，7 项分别是：

1. adb 连上了
2. 包已安装，能读出 `versionName` / `versionCode`
3. 启动后**停在**前台（不是闪一下就退回原桌面）
4. 崩溃日志里没有它
5. 界面语言是中文
6. 默认桌面的归属（低版本看 `mHomeProcess`，高版本看 `cmd package resolve-activity`）
7. 没有停用任何桌面类应用 —— 保证随时能回原桌面

第 6 项报「警告」是正常的：第一次装完还没在电视上选过「始终」。让用户按一次遥控器 Home，在系统弹出的选择器里选「主屏幕」并点「始终」，再跑一次就变「通过」。

## 需要人动手的两步

脚本能装的都装完了，剩下这两件必须有人在电视前：

1. **选默认桌面**：按遥控器 Home → 选择器里选「主屏幕 / CleanYourTV」→ 点「始终」。不选的话，Home 键每次都会弹选择器。
2. **如果遥控器 Home 键不管用**：个别国产系统把 Home 键码改掉了（海信 VIDAA 把 `KEYCODE_HOME` 映射成 `KEYCODE_F12`），需要在 `launcher/app/src/main/res/values/config.xml` 里补一条映射，改完重新装。让用户实按一次遥控器确认，**不要用 `adb shell input keyevent 3` 的结果当成遥控器的结果** —— 那注入的是键码，不是物理按键。

## 装不上时

按报错对号入座，别反复重试：

| adb 报错 | 含义 | 怎么办 |
|---|---|---|
| `INSTALL_FAILED_OLDER_SDK` | APK 的 minSdk 高于电视 | 加 `--build` 重跑，脚本会按这台电视的 SDK 编 |
| `INSTALL_FAILED_VERIFICATION_FAILURE` | 厂商禁止侧载 | 这条路走不通，只能做去膨胀，见 `references/troubleshooting.md` |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名不一致 | `adb uninstall com.gathin.tvhome` 后重装 |
| `unauthorized` | 电视没授权 | 电视上点「允许 USB 调试」 |

更多见 `references/troubleshooting.md`。

## 边界

- **不要停用任何系统包**。这个 skill 只装桌面、只验证。去膨胀是另一件事，必须走 `tools/disable.sh` 并遵守仓库 `PROMPT.md` 的安全规则（永远 `disable-user`，永不 `uninstall`，动之前先备份）。
- **不要为了装上而降 `minSdk`**。老机器用 `-PlauncherMinSdk`，改的是构建参数，不是源码默认值。
- **不要用别处编译的 APK**。签名和 minSdk 都对不上时装上了也说不清是谁的问题。
- 电视上如果已经有别的第三方桌面，先问清楚用户想留哪个再动手。

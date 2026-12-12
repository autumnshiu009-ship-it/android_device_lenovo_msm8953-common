# build60-65 预装第三方应用（build65 移除 Magisk）

## 分层策略

| 应用 | 安装方式 | 位置 | 可更新/卸载 |
|---|---|---|---|
| Via | 系统应用（`android_app_import`） | `/product/app/Via/Via.apk` | 可更新，不可卸载 |
| PinyinIME（谷歌拼音魔改） | **系统应用**（`android_app_import`，build61） | `/product/app/PinyinIME/PinyinIME.apk` | 可更新，不可卸载（可停用） |
| 抖音 | 首次开机用户安装（`pm install -r --user 0`） | `/data/app`，APK 源文件在 `/system/etc/p8-preinstall/Douyin.apk` | 可更新、可卸载 |
| 阅读（Legado） | 同上 | `/data/app`，源文件 `/system/etc/p8-preinstall/Legado.apk` | 可更新、可卸载 |
| 哔哩哔哩车机版（Bilibili） | 同上 | `/data/app`，源文件 `/system/etc/p8-preinstall/Bilibili.apk` | 可更新、可卸载 |
| LocalSend | 同上（build61 新增） | `/data/app`，源文件 `/system/etc/p8-preinstall/LocalSend.apk` | 可更新、可卸载 |
| Magisk（管理器） | 仅 build63/64；**build65 起移除** | 不预装（APK 仅留在源码做可选 host 工具/记录） | — |
| Sonify（音乐） | 同上（build64 新增） | `/data/app`，源文件 `/system/etc/p8-preinstall/Sonify.apk` | 可更新、可卸载 |

- Via 保持系统应用，作为默认浏览器（`config_defaultBrowser=mark.via`）。
- **PinyinIME（build61）改为系统应用**：owner 要求 yvfng 魔改谷歌拼音
  预编译进系统，不走首次开机 `pm install`；但保留作者 `CN=Marvis` 签名，
  **不重签**。APK 由 `android_app_import` 以 `preprocessed: true` +
  `presigned: true` 原样复制到 `/product/app/PinyinIME/PinyinIME.apk`。
  `p8_preinstall.sh` 首次开机只执行
  `ime enable com.google.android.inputmethod.pinyin/.PinyinIME`，**不写
  `default_input_method`**；AOSP LatinIME
  （`com.android.inputmethod.latin/.LatinIME`，位于
  `/system/product/app/LatinIME/`）应是默认输入法。（build65 曾加入一次性
  默认输入法修复服务，build68 已移除。）`ime enable` 仍有独立 marker
  `p8_ime_enabled`/`/data/local/tmp/p8_ime_enabled`：失败会在后续开机重试，
  成功后不再重复启用（用户之后主动停用不会被脚本改回）。
- 抖音/阅读/哔哩哔哩车机版/LocalSend/Sonify 的 APK 由 `prebuilt_etc` 原样复制到
  `/system/etc/p8-preinstall/`，**不作为系统应用安装**。`init.p8.rc` 的
  `p8-preinstall` 服务在 `sys.boot_completed=1` 执行
  `rootdir/etc/p8_preinstall.sh`，对每个 APK 执行 `pm install -r --user 0`，
  安装为 `/data/app` 用户应用。
- **Sonify（build64）**：owner 提供的 Sonify 0.2.8 APK 使用作者调试签名
  `CN=Android Debug`（不是商店签名），`prebuilt_etc` 原样复制到
  `/system/etc/p8-preinstall/Sonify.apk`，首次开机 `pm install -r --user 0`
  安装为 `/data/app` 用户应用；不重签、不做系统应用。A/B 期间不启动它。
- **Magisk（build63/64）已从 build65 移除**：owner 决定不再预置 Magisk
  （boot 级 root 在这台锁 BL 上会进 900e，已实测）。`p8_preinstall_Magisk`
  模块、`PRODUCT_PACKAGES` 条目、`p8_preinstall.sh` 的
  `com.topjohnwu.magisk`/版本策略全部删除；build65 镜像内没有
  `/system/etc/p8-preinstall/Magisk.apk`，也不安装管理器。源码目录中的
  `Magisk.apk` 仅保留给 `P8_ROOT_PATCH=1` 的可选 host boot 工具/记录，不复制
  进镜像。历史说明见 `docs/build63-root.md`。
- 首次安装完成后脚本写入 build62 的 v2 marker：
  `Settings.Global.p8_preinstall_done_v2`（SettingsProvider 持久化在
  `/data/system/users/0/settings_global.xml`），并额外写
  `/data/local/tmp/p8_preinstall_done_v2` 作为兜底。每个包还有
  `p8_pkg_<package>` marker（Settings.Global + `/data/local/tmp`）：成功安装
  或确认已存在后写入；用户之后卸载不会自动装回。旧
  `p8_preinstall_done` marker 只用于 build60/61 脏刷迁移：旧列表中缺失的
  Douyin/Legado/Bilibili 视为用户卸载（补 marker 不重装），LocalSend（build61）
  和 Sonify（build64）是新增项，缺失时安装。raw 文件 `/data/system/p8_preinstall_done` 不可行
  （shell 域被 `neverallow appdomain system_data_file:dir ... write` 禁止写
  `/data/system`）。
- 如果某个 APK 安装失败，marker 不写入，下次开机会重试（已安装的会重新
  `pm install -r`，同签名覆盖）。
- **PiliPlus 已弃用（build60）**：build59 的 PiliPlus 系统应用因 Flutter
  `libflutter.so`/VM snapshot invalid 启动即 SIGSEGV，用户应用安装可正常；
  owner 已明确改用哔哩哔哩车机版（`com.bilibili.bilithings` 2.7.20）。
  PiliPlus 原始 APK 仍保留在 `~/android/p8-apps/piliplus/` 以便回滚。
- **哔哩哔哩车机版说明**：BYD 测试证书签名（非 B 站官方 key），owner 提供；
  targetSdk 28、minSdk 24、arm64-v8a、`extractNativeLibs=true`（22 个压缩
  JNI 库，`pm install` 会解压到 `/data/app/.../lib/arm64`）。build60 上机
  横屏首页正常。

## PinyinIME 系统应用的 native 库布局（build61）

yvfng APK 的 manifest 没有 `extractNativeLibs="false"`（默认 true），
`lib/arm64-v8a/*.so` 在 APK 内是 **Deflate 压缩**的：

| 库 | 未压缩大小 | SHA-256 |
|---|---:|---|
| `liben_data_bundle.so` | 9,456 B | `c96feea4652afcf1ae5f89d2bc2aa3542c02e78d690f0ed8f4bd75ac727a7d72` |
| `libgnustl_shared.so` | 1,095,984 B | `dd5b244c523dc6f25a9ec985bc4d2d79a7af3fc7a0ac2cbf9f63ebd18abb0607` |
| `libhmm_gesture_hwr_zh.so` | 6,926,712 B | `273c69c25124fbdbdc80a44acfd74b057494dcb91e563e5df511986566deadcf` |
| `libhwrword.so` | 2,373,728 B | `2e83a783516bed796e4700cb9587433330b287c53005de830f11783d6922544f` |
| `libpinyin_data_bundle.so` | 10,092,544 B | `ceef87fe4a24e1992d9202350873c57e82e6ea7e5664649fa51f09400f9b34bf` |

PMS 对**未更新的系统应用**不做 JNI 解压
（`PackageAbiHelperImpl.shouldExtractLibs()`：
`isSystemApp && !isUpdatedSystemApp` → `extractLibs=false`），而该 APK 是
`/product/app/PinyinIME` 目录内的单 APK（cluster-install 布局），PMS 推导出的
`nativeLibraryDir` 是 `/product/app/PinyinIME/lib/arm64`。因此 build61 把这
5 个未压缩 `.so` 由 `PRODUCT_COPY_FILES` 放到该目录（源文件在
`prebuilts/apps/PinyinIME-libs/arm64/`），使 `System.loadLibrary()` 直接成功；
APK 本身仍保持原签名和 sha256 不变。APK 内还自带一个兜底 loader（从 APK
解压到 `files/temp_lib_*` 再 `System.load`），sidecar 让常规加载路径
不必依赖它；`libhwrword.so` 的 `DT_NEEDED` 包含 `libgnustl_shared.so`。

## 来源与版本

| 模块 | 包名 | 版本（versionCode） | 文件 | SHA-256 | 来源 |
|---|---|---|---|---|---|
| Via | `mark.via` | 7.5.0 (20261125) | `Via.apk` | `47cc578541dbfa9ed6b65072565e2ef258a246c4eff7a60b6d8db626f15f1587` | 官方直链 <https://res.viayoo.com/v1/via-release-cn.apk>（2,804,225 B） |
| PinyinIME | `com.google.android.inputmethod.pinyin` | 4.5.2魔改版v1.7.0-arm64-v8a (4522340) | `PinyinIME.apk` | `4c6ac8ae67ec5ed529b1ed71b4be090b538adec17a69f847d62430989373078a` | owner 提供 `~/android/p8-apps/gpinyin/yvfng-PinyinIME-v1.7.0-arm64.apk`（21,587,512 B）；yvfng 发布页 <https://yvfng.com/PinyinIME/> 的 v1.7.0-arm64 包（非 Google 官方包） |
| Douyin | `com.ss.android.ugc.aweme` | 9.9.1504 (9901504) | `Douyin.apk` | `5f25a4581f3851bd8492fe00369f95a6e1a64067d6146fa8d7f45ec6492659f3` | 从本机 P8 设备提取（`~/android/p8-apps/douyin/base.apk`） |
| Legado（阅读） | `io.legado.app.release` | 3.24.022412 (15155) | `Legado.apk` | `5ead9c085fbaaf8ddae51a87298cc89bb94ca89468835c5942ebd5fba3894131` | 从本机 P8 设备提取（`~/android/p8-apps/legado/base.apk`） |
| 哔哩哔哩车机版 | `com.bilibili.bilithings` | 2.7.20 (2072007) | `Bilibili.apk` | `d8475a7d538e3f13607cd1f9148c31b7174e670d71c0f615444f1eb7ca772018` | owner 传输的 BYD 车机版 APK（`/home/autumn/lan-inbox/files/2025年8月6日更新哔哩哔哩车机版-2.7.20.apk`，26,666,605 B） |
| LocalSend | `org.localsend.localsend_app` | 1.19.0 (653) | `LocalSend.apk` | `bdc69f794ef493dbcf437f2ba8d959ece1712eff50f3f6274970f11c5bdb1bce` | owner 提供 `~/android/p8-apps/localsend/LocalSend-1.19.0-arm64.apk`（46,760,593 B）；GitHub 官方 release v1.19.0 arm64 APK |
| Magisk（管理器）**（记录；build65 不预装）** | `com.topjohnwu.magisk` | 31.1 (31100) | `Magisk.apk` | `89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7` | GitHub 官方 release v31.1 `Magisk-v31.1.apk`（10,679,283 B），<https://github.com/topjohnwu/Magisk/releases/download/v31.1/Magisk-v31.1.apk> |
| Sonify | `com.sonify.music` | 0.2.8 (16) | `Sonify.apk` | `d7cc471382738e49d161d8c1fd0df44e5c7aa9e916aea43f53ed9d965ed4cc7e` | owner 提供 `~/android/p8-apps/sonify/Sonify-v0.2.8.apk`（29,224,504 B）；targetSdk 34 |

## 签名（apksigner verify --print-certs）

| 模块 | 签名方案 | 证书 SHA-256 | 证书 DN |
|---|---|---|---|
| Via 7.5.0 | v1 + v2 | `3df7f89d3b8d1315f05710c914fccbcf3a4e24980afddccb8dcebde90836a390` | `CN=Various Tu, L=广西, ST=广西, C=CN` |
| PinyinIME | v2 + v3 | `2542aa8bbdeafaf678ba4cd8876625c085ca6f6c0b06aa7959f51cec9027d2bf` | `CN=Marvis, OU=Dev, O=Marvis, L=SH, ST=SH, C=CN`（非 Google 官方签名） |
| Douyin | v1 + v2 | `d7811ec4166fea6cc720ba66699dc84b584ac9e6986613a76d4e43d8cbe32b27` | `CN=Micro Cao, OU=ByteDance, O=ByteDance, L=Beijing, ST=Beijing, C=CN` |
| Legado | v1 + v2 + v3 | `93a28468b0f69e8d14c8a99ab45841cef902bbba3761bbfee02e67cba801563e` | `CN=legado, OU=legado, O=legado, ...` |
| 哔哩哔哩车机版 | v2 | `0c9b09179f1fc8944b3c9fc6af5d41ffd2400e78d1bea566fd806f189f60ce6f` | `EMAILADDRESS=987654326@byd.com, O=比亚迪汽车工业有限公司测试, OU=ITCENTER_H_TEST, CN=987654326`（BYD 测试证书） |
| LocalSend | v2 | `3220c353a73cfbd0c2f3052471c445324cf452bcba26de1c473a52fe5c44e1d6` | `O=LocalSend` |
| Magisk 31.1（记录；build65 不预装） | v2（官方） | `b4cb83b4dad99f997dbe872f013aa16c14eec41d167021f371f7e1330f273ee6` | `CN=John Wu, L=Taipei, C=TW`（官方签名，禁止重签） |
| Sonify 0.2.8 | v2（作者调试签名） | `a82bc123651b47db1011b3fdde6e9a2b6333fe593d933565d673aac4a107abb7` | `C=US, O=Android, CN=Android Debug`（作者调试签名，不是商店签名；不重签） |

## 单 APK / ABI

均为单 APK，无 split：

- Via：无 native code（纯 Java/Kotlin）
- PinyinIME：`arm64-v8a`（APK 内 JNI 为 Deflate 压缩；系统应用 sidecar 见上）
- Douyin：`armeabi-v7a`（32 位；msm8953 设备保留 32 位运行时）
- Legado：`arm64-v8a` `armeabi-v7a` `x86` `x86_64`
- 哔哩哔哩车机版：`arm64-v8a`
- LocalSend：`arm64-v8a`（Flutter）
- Magisk 31.1（记录；build65 不预装）：`arm64-v8a` `armeabi-v7a` `x86` `x86_64`（管理器 APK 多 ABI；本机用 arm64）
- Sonify 0.2.8：`arm64-v8a` `armeabi-v7a`

## 构建属性

- Via：`android_app_import` + `preprocessed: true`，保留作者 v2 签名（soong
  要求 targetSdk ≥ 30 的 presigned APK 必须 preprocessed，否则解压 JNI 会
  破坏 v2 签名）。Via 无压缩 JNI、zipalign 通过，不需要 skip 检查。
- PinyinIME：`android_app_import` + `presigned: true` + `preprocessed: true`
  + `skip_preprocessed_apk_checks: true`（targetSdk 34；APK 内 JNI 压缩，
  不能走常规的 uncompressed-JNI 检查；`preprocessed` 才会原样复制并保留 v2
  签名）。`product_specific: true`，`dex_preopt: enabled: false`。JNI 由
  `p8_preinstall` 之外的 `PRODUCT_COPY_FILES` 以未压缩形式放到
  `/product/app/PinyinIME/lib/arm64/`。
- Douyin/Legado/Bilibili/LocalSend/Sonify：`prebuilt_etc` 原样复制为普通文件，
  签名不受构建影响；不使用 `android_app_import`，因此不会被扫描为系统应用。
  Sonify 绝不重签；作者调试签名不同于商店签名，系统不会以平台签名覆盖。
  Magisk（build63/64）已从 build65 移除，不再复制/安装。
- Via/PinyinIME 的 `dex_preopt: enabled: false`：第三方预编译包无构建
  profile，设备首次开机后由 background dexopt 处理（`p8_preinstall.sh` 只对
  三个启动相关用户应用做 best-effort `pm compile`）。

## build61 静态验证清单（构建后）

1. `system.img` 内 `/product/app/PinyinIME/PinyinIME.apk`（镜像内部路径
   `/system/product/...`，运行时经 `/product` 符号链接）存在，sha256 等于
   `4c6ac8ae…`（`preprocessed` 应逐字节一致）。
2. `/product/app/PinyinIME/lib/arm64/` 下 5 个 `.so` 存在，sha256 与上表一致。
3. `/product/app/LatinIME/LatinIME.apk` 仍在（AOSP LatinIME 未被覆盖）。
4. `p8_preinstall.sh` 不写 `default_input_method`（build68 起不再有单独的一次性
   默认输入法修复）。
5. `p8_preinstall.sh` 包含 LocalSend 的 install/verify 条目，PinyinIME 不在
   `pm install` 列表；`installed-files.txt` 含 `PinyinIME.apk` + 5 个 `.so`。

## build64 Sonify 用户应用（预装）

- Sonify 0.2.8（`com.sonify.music`，versionCode 16，targetSdk 34，
  arm64-v8a/armeabi-v7a，29,224,504 B，sha256
  `d7cc471382738e49d161d8c1fd0df44e5c7aa9e916aea43f53ed9d965ed4cc7e`，
  作者调试签名 `CN=Android Debug`）。
- `prebuilt_etc p8_preinstall_Sonify` → `/system/etc/p8-preinstall/Sonify.apk`；
  `p8_preinstall.sh` 的 `PACKAGES` 加 `com.sonify.music:Sonify.apk:1`；
  首次开机 `pm install -r --user 0` 安装为 `/data/app` 用户应用，可更新/卸载，
  卸载不复活。原始 APK 不重签；A/B 期间不启动。

## build63/64 Magisk 管理器（build65 已移除）

- build63/64 曾通过 `prebuilt_etc p8_preinstall_Magisk` →
  `/system/etc/p8-preinstall/Magisk.apk` + `pm install -r --user 0` 安装管理器
  （官方 `Magisk-v31.1.apk`，10,679,283 B / `89cefac0…`，versionCode 31100，
  `CN=John Wu` 官方签名；不重签）。
- **build65 起移除**：模块、`PRODUCT_PACKAGES`、`p8_preinstall.sh` 的
  `com.topjohnwu.magisk` 与版本策略全部删除；镜像内无 Magisk APK/管理器，
  默认 boot 也无 root。APK 文件仅留在源码目录供 `P8_ROOT_PATCH=1` 的可选
  host boot 工具/记录。
- 历史细节（build63/64 的 root boot、`.backup/.magisk`、可选 host 工具）
  见 `docs/build63-root.md`。

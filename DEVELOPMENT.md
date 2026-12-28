# 开发与维护

本文面向维护者，记录技术约束、代码职责和构建发布方法。用户使用说明见 [README](README.md)，Agent 工作规范见 [AGENTS](AGENTS.md)。不在这里记录每次调试的过程或设备临时状态。

## 模块边界

- 应用名称为「游戏助手键鼠解锁」，应用 ID 为 `io.github.ffdvdgd.opluskeymap`，源码仓库为 `FFDVDGD/oplus-keymap-anywhere`，项目采用 MIT 许可证。
- 使用现代 libxposed API 102，`module.prop` 声明 `staticScope=true`，作用域仅为 `com.oplus.games`；`KeyboardHook` 再检查包名与主进程。
- 模块不修改系统或游戏 APK，不扩大游戏助手原生的游戏支持范围。模块自己的设置页面由普通 Activity 处理输入，不扩大 Xposed 作用域。
- 不按游戏助手版本号限制启用。目标类、方法和类型兼容时尝试安装，失败时记录错误并保留原有行为；不能仅凭签名一致就宣称新版本已验证。
- 已在 OPD2413、Android 16 上完成游戏助手 10.34.21、10.42.5、11.1.2 与 11.2.2 的基础验证。键盘判断只接受非虚拟的完整键盘，包括 scrcpy UHID 与 OTG；不能把 SDK 注入、手写笔或音量键当作完整键盘。
- `KeyboardHook` 按已核对的目标类区分布局：`TouchControlManagerNew` 存在时再按 `KeyboardManager` 与旧版 `c` 区分 10.x 布局，不存在但存在 `c` 时走 11.x 精简混淆布局。11.1.2 的键盘管理器是 `zl9`；11.2.2 的 `zl9` 是其他接口，键盘管理器改为 `yq9`。校验结构时不触发静态初始化。`MouseIdleHook` 与 `WheelHook` 沿用同一布局判定，并核对字段、方法与返回类型。不扫描猜测其他目标，未知结构仍走原有错误处理。

## 代码职责

Hook、服务连接和按键处理使用 Java，位于 `src/main/java/io/github/ffdvdgd/opluskeymap/`；设置界面使用 Kotlin、Jetpack Compose 与 Miuix，位于 `src/main/kotlin/io/github/ffdvdgd/opluskeymap/`：

| 文件 | 职责 |
| --- | --- |
| `KeyboardHook` | 模块入口、键盘厂商限制解除、外接键盘适配与 F1–F12 映射拦截 |
| `FunctionKeys` | F1–F12 的 Android 键码范围与原生映射标签互转 |
| `MouseIdleHook` | 游戏名单判定、500 ms 自动松开抑制、输入拦截、触摸释放与复位 |
| `WheelHook` | 多方向轮盘的编辑入口、配置查找、原生触点与生命周期适配 |
| `DirectionalWheel` | 新增轮盘各自的方向、修饰键和移动任务状态 |
| `SliderHook`、`SliderConfig` | 滑杆编辑会话、按游戏存取配置、按键分发与移动调度 |
| `SliderPanel`、`SliderView` | 键位工具栏、滑杆属性、端点拖动、绑键和键帽显示 |
| `MappingPlacement` | 仅在工具栏新增映射时，为原生控件和滑杆查找靠近默认位置的空位 |
| `LinearSlider` | 单条滑杆的点按、连续移动、双键暂停和触点释放 |
| `SettingsApp` | LSPosed 服务连接、配置读写、向游戏助手发送操作请求 |
| `SettingsPage.kt` | Miuix 主题与共用布局、服务状态、Activity 原生快捷键分发 |
| `SettingsActivity.kt` | 分组首页、宽屏双栏、独立窗口按键绑定、复位入口 |
| `GameSelectionActivity.kt` | 应用列表、图标、搜索、已选置顶 |
| `ShortcutKeys` | 键盘/鼠标侧键归一化、按下状态、去重与操作优先级 |

增加设置时沿用这一分工：保存与服务连接归 `SettingsApp`，独立选择页面继承 `SettingsPage`，首页按功能分组。不要把新设置全部堆进游戏选择页。

## 输入行为约定

### 多方向轮盘须隔离配置和运行状态

只在添加方向轮盘时绕过原生同类型查重，保留配置未就绪时的禁用状态。首个轮盘保留原有配置；新增轮盘从 `-2000` 向下分配未占用的配置标识，避免 Room 的 `(type, pkg, keyCode)` 主键相互覆盖。配置标识不是底层触点 ID，后者仍由游戏助手分配。

当前列表中的第一个轮盘继续使用原生运行逻辑，其余轮盘各自保存按下顺序、中心、修饰键偏移和移动任务，沿用原生坐标转换、随机偏移及 12 段移动节奏。输入接管位于原生游戏、编辑和键盘开关判定之后，不扩大生效范围。

新增轮盘在进入编辑、清空配置、移除输入过滤器、停止原生任务或禁用键盘时释放。移动、触点增删和强制复位共用 `KeyboardHook.INPUT_LOCK`；延迟回调同时检查任务和触点对象身份，不能只比较会被复用的槽位。强制复位先停止新增轮盘任务，在底层清理成功前不允许新增轮盘重建触点。

### 双键滑杆随原生编辑器保存

`SliderHook` 在游戏助手的 `KeyMouseFloatView` 中挂载滑杆，编辑期间临时扩展工具栏。端点以窗口宽高的比例保存。原生「完成」调用 `setKeyIconAlpha` 时，将草稿按游戏包名写入游戏助手私有的 `opluskeymap.sliders` 偏好文件，不改原生映射表。退出编辑时重新读取已保存的配置，因此取消也会撤销本次删除和恢复默认操作。

每条滑杆通过 `WheelHook` 使用独立触点。首次按下移动一步，按住超过 140 ms 后按经过时间移动。两键同按时保留触点并暂停，最后一个键松开时在最后的移动坐标抬起。当前位置只保存在内存中。滑杆与新增轮盘共用输入锁、工作线程和强制复位流程，编辑中或按键未释放时不交接热重载。

原生鼠标处理会跳过编辑状态和没有鼠标视角映射的游戏。`MouseIdleHook` 在原生分流前检查鼠标的 `AXIS_VSCROLL`，仅在滑杆等待绑定或当前游戏的滑杆已绑定对应方向时接管。每格按点按步长移动，单独滚动后立即抬起；与键盘长按混用时沿用同一触点。滚轮方向只在滑杆配置中使用负值标识，不作为键盘键码分发。

### 鼠标保持只改变 500 ms 路径

`MouseIdleHook` 记录计时任务启动时的游戏、触点和目标进程的 Kotlin Unit，仅在任务正常延迟完成、仍为同一触点且名单及映射状态满足时跳过自动 UP 和重新 DOWN 标记。异常与取消仍走原流程。

首次按下的 20＋80 ms 任务、边界重定位、其他按键松开保持原样。不能通过取消整套任务来实现保持，否则会破坏后续移动的状态更新。名单默认为空；移出名单、关闭映射/鼠标模式、进入编辑或退出游戏时释放模块保持的触点，不释放已经替换的新触点。

### F1–F12 保留原生映射处理

补充原生 `KeyCodeConversion` 的键码与标签双向转换，使 F1–F12 可用于普通映射和方向轮盘；11.x 中 `KeyCodeConversion` 被内联到编辑回调，因此精简布局在输入监听中按原有游戏、屏幕与编辑判定直接向编辑器监听分发 F1–F12，并补充组合键中心键查重。强制拦截位于原生按键处理后的事件转发入口，只抑制同一次处理中的 F 键原事件，不提前跳过映射逻辑；未绑定、重复按下与抬键也不转发。

生效范围沿用原生输入过滤器的游戏和屏幕状态判定。没有进入原生游戏按键处理的事件照常转发，不影响其他应用，也不依赖鼠标保持名单。模块已有快捷键继续优先处理。

### 快捷键只在指定界面独占

- 手动松开与强制复位分别绑定单个按键，支持键盘和鼠标 BACK/FORWARD 侧键；不检测冲突、不提供侧键预设。
- `ShortcutKeys` 处理两类事件并保留一次按下的所有权，避免重复执行或漏掉导航拦截。长按与抬键不重复执行；同键时强制复位优先。
- 游戏中的拦截入口在原生转发之前，仅在键鼠映射已开启、游戏有效且屏幕可交互未锁定时启用。模块页面单独处理快捷键，其他应用保持原有输入行为。
- 绑定框捕获按下后继续接收抬键，防止记录绑定时误执行新操作。清除绑定不改其他设置，升级保留已有配置。
- 模块清单开启预测性返回，使用 Activity 默认导航；不为 BACK 绑定增加单独的返回拦截或动画流程。

### 热重载须交接生命周期

`module.prop` 的 `autoHotReload=true` 请求框架在模块更新后热重载，仍取决于框架是否实现 API 102 热重载。首次从不支持该生命周期的旧模块升级，须先重启一次游戏助手。

`KeyboardHook.onHotReloading` 在共用输入锁下检查映射触点、计时任务、快捷键、轮盘按下状态与异步复位；忙碌时拒绝重载，不自动释放正在使用的触点。空闲时注销广播与设置监听，清除模块 Handler 回调，停止轮盘线程；等待线程退出时不能持有输入锁。交接数据只包含游戏助手 Context、ClassLoader、共用锁与鼠标状态布尔数组，不传递旧模块对象。

`onHotReloaded` 移除旧 Hook，在已经 attach 的 Context 中直接重新安装，不等待再次触发 `Application.attach`。冷启动处于 `Application.attach` 时 `LoadedApk` 尚未完成 `setOuterContext`，因此重置广播延后到主线程消息队列在 `Application` 上下文就绪后注册，保证后续热重载时注销与注册使用同一外层 Context。名单与快捷键仍从远程设置读取，输入锁沿用上一代对象，鼠标过滤与模式状态从上一代恢复。

### 强制复位须清理底层残留

首页复位和复位快捷键复用同一操作，不受游戏名单限制。操作先取消待执行任务，异步等待任务完成，再释放映射触点、清理记录及鼠标临时状态；正常鼠标保持不能取消首次按下任务，显式强制复位可以。

游戏助手的接触列表可能已经清空，底层仍保留映射触点；游戏模式外原生包装层也可能丢弃 UP。因此复位通过 OPlus 输入服务释放映射命名空间，而不是只清空 Java 列表。现有实现释放记录中的 `contactId + 11`，并补发 11–29 范围的 UP；不能扩大到正常手指触摸或其他输入来源。

模块到游戏助手的操作请求使用同签名权限保护的定向有序广播。没有接收者返回未响应，执行出错返回失败；只有完成清理后才返回成功。维护时保留这一区分。

## 构建与签名

使用 Windows PowerShell、JDK 21 和 Android SDK（platform 37 及 build-tools）。Gradle Wrapper 固定为 9.7.1，Android Gradle Plugin 为 9.4.1，Kotlin / Compose 编译插件为 2.4.20；使用 AGP 内置 Kotlin，Miuix UI 与 Preference 为 0.9.4。

```powershell
.\build.ps1
# SDK 或 JDK 不在默认位置时：
.\build.ps1 -Sdk 'D:\Android\Sdk' -Jdk 'D:\Java\jdk-21'
```

SDK 默认位于 `%LOCALAPPDATA%\Android\Sdk`。JDK 使用 `JAVA_HOME`，未设置时使用 Android Studio 的 JBR。脚本调用 Gradle Wrapper 构建 Release；Gradle 下载编译依赖，libxposed API 102.0.0 仅用于编译，service/interface 102.0.0 随 APK 打包。依赖许可随 APK 放在 `assets/licenses/`。

应用 ID、SDK 级别与 versionCode/versionName 以 `build.gradle.kts` 为准。Release 使用 R8 和资源裁剪；`proguard-rules.pro` 保留 LSPosed 从 `META-INF/xposed/java_init.list` 加载的 Hook 类及反射访问的鼠标 Hook 结构，不改写静态作用域文件。

输出为 `dist/oplus-keymap-anywhere.apk`，编译产物位于 `.amp/in/gradle-build/`，本地签名密钥为 `.amp/in/development.jks`。发布必须沿用同一密钥，避免无法覆盖安装；密钥不进入 Git。脚本先完成 Release 构建、签名和校验，再更新输出，避免把失败构建当成新包。

## 验证与发布

基础验证为构建、签名、设置读写与 Hook 载入；界面变化检查实机渲染。用户已确认鼠标保持、手动松开和强制复位正常，游戏内验证由用户完成。调试材料只保存在被忽略的 `.amp/in/`，不写进公开使用文档。

JVM 测试使用 `./gradlew.bat testDebugUnitTest`，覆盖多轮盘独立操作、方向切换、修饰键顺序、取消后的触点复用、滑杆点按与长按、双键暂停和反向移动、行程边界，以及 F1–F12 标签双向转换和范围边界，不向设备发送映射输入。

发布前核对 `build.gradle.kts` 与最终 APK 中的 versionCode/versionName、中文名称和签名；按功能拆分可编译的提交。标签格式为 `<versionCode>-<versionName>`，1.3 为 `4-1.3`；Release 标题和说明使用中文，附带 APK。发布后核对标签指向、Release 附件和下载文件校验值。

LSPosed 官方目录材料为合规应用 ID、README、SUMMARY 与 APK Release。目录仓库应只承载说明与发行，不转移整个源码仓库；收录申请入口为 [Xposed-Modules-Repo/submission](https://github.com/Xposed-Modules-Repo/submission)，需要独立授权，不能把「资料已准备」写成「已经收录」。

### 官方目录单向同步

`.github/workflows/sync-module-repo.yml` 从源码仓库同步到 `Xposed-Modules-Repo/io.github.ffdvdgd.opluskeymap`：`main` 上的 README、SUMMARY 或 LICENSE 更新时同步这三个文件；发布或编辑 Release 时，同时同步中文说明和原始 APK，不重新构建。README 中不在同步范围内的文件须链接到源码仓库的绝对地址。

官方仓库的 Release 标题按目录规范使用 versionName，标签仍为 `<versionCode>-<versionName>`。APK 校验一致后才发布目标草稿；已发布的同名 APK 不一致时停止，不覆盖安装包。重复运行不创建多余提交，不改动一致的 Release，也不删除目标仓库的其他文件。

首次设置：在源码仓库的 [Actions Secrets](https://github.com/FFDVDGD/oplus-keymap-anywhere/settings/secrets/actions) 添加 `MODULE_REPO_TOKEN`。令牌使用拥有目标仓库写权限的账户创建的专用 **classic PAT**，仅勾选 `public_repo`，设置有效期并在到期前更换；不要使用日常 CLI 凭据。GitHub 的内置 `GITHUB_TOKEN` 不能跨仓库写入，fine-grained PAT 目前不支持组织仓库的外部协作者场景。令牌只在 GitHub 的安全输入框中填写，不写入源码、文档或对话。

可在 Actions 中手动运行「同步 LSPosed 官方目录」：`release_tag` 为 `latest` 时同步最新正式版，指定标签时同步该版本，留空则仅同步说明。发布源 Release 时先上传 APK，再发布；只补传附件不会触发 Release 编辑事件，需手动运行同步。脚本也可用已登录的 `gh` 和 Python 3.11+ 执行：`python .github/scripts/sync_module_repo.py --release latest`。

仓库 About 的 Description 和 Home Page 不由工作流修改，须在 GitHub 网页分别设置为模块名称和支持链接；官方目录要求资料完整后才展示，完成同步不等于已在目录中可见。

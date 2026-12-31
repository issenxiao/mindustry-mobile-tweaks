# Mobile Tweaks（Mindustry 移动端操作优化 Mod）

纯客户端 Java Mod，通过替换 `Control.input` 的 `InputHandler`（`MobileInput` 子类）来优化移动端操作，不改动服务端逻辑，可单端使用。

## 已实现功能

### 1. 单击建筑 → 打开对应建造分类菜单（不自动选中方块）

在正常游玩状态（未选方块、未进入放置 / 拆除 / 指挥 / 示意图 / 重建 / 连线等模式、没有弹窗或键盘）下，**单击场景中的一座建筑**：



* 自动打开建造 HUD，并把建造面板切到该建筑方块所在的分类（例如 配送 / 生产 / 电力 / 防御……）；

* **不会**自动选中该方块、不会修改 `input.block`/`lastConfig`，也不会进入放置模式；

* 打开菜单后，在建造菜单里点击对应方块图标才会真正选中该方块并进入放置模式；

* 吞掉这次点击，不触发原版建筑点击交互；双击仍保留原版行为：若紧接着收到第二击（`count >= 2`），会回滚单击时临时切换的菜单状态，再交给原版 `MobileInput.tap` 处理（双击炮台/单位进入控制，双击普通建筑打开配置/库存等）。

限制与行为说明：



* 残骸 / 建造中的建筑会用其目标方块（`ConstructBuild.current`）判断分类与可建造性；处于迷雾、未解锁或当前环境不可放置的方块不打开菜单，此时行为与原版一致。

* **核心（初代核心、次代核心、终代核心及埃里克尔核心）例外**：单击核心不会打开建造分类菜单，而是走原版点击逻辑显示核心库存（以及核心配置界面）。

* 只处理 “可见且可放置” 的方块；核心（Core）等不可建造建筑不会触发。

* 仅在移动端生效（`Vars.mobile` 为 true）。

### 2. 长按拖动摆放传送带 → 折线路径 + 自动转向

选中传送带类方块（`block.conveyorPlacement`：传送带、装甲传送带、导管、管道、堆叠传送带、溢流管道等）后，**长按并拖动**：

* 路径跟随手指形成正交折线（方向锁定为主轴直线，垂直方向明显偏离或停止沿主轴移动时在当前位置转角）；
* 每格传送带自动朝向下一个格子，到达转角格时自动转向到下一段方向（终点格沿用前一段方向）；
* 手指沿原路回退时会截断路径，回到已走过的格子则自动收缩；
* 路径遇到障碍物（建筑、岩石、悬崖、不可建造地形等）时，按每一段直线分别触发原版 `handlePlacementLine` 的桥替换逻辑：自动在障碍物两侧放置传送带桥（`bridge-conveyor`，导管/管道等使用对应的桥上建筑），跨过最长 4 格距离的障碍段；
* 常态下长按己方已建成的传送带类方块时，自动选择其当前可用的下一档升级方块，并向传送带起点与终点追踪整条连续传送带，生成覆盖整条的升级蓝图（例如基础传送带 → 钛传送带，钛传送带 → 装甲传送带；导管、管道、堆叠传送带同理）；
* 常态下长按己方其他可升级建筑也会生成快速升级蓝图并加入待确认队列：
  * 墙体：升级与按住位置相连（含对角相邻）的同类墙体群，如铜墙 → 钛墙 → 塑钢墙 → 钍墙 → 相位墙 → 电涌墙（大型墙与埃里克尔墙同理）；
  * 钻头：升级为同尺寸的下一档钻头，如机械钻头 → 气动钻头 → 激光钻头 → 冲击钻头；
* 常态下开火/手动射击仅在长按空白地面时生效；长按建筑或非空白格不会误触发开火，已建成传送带则优先进入整条升级预览；
* 转角格若被前一段用作桥端点，会保留其桥配置并与后一段正确衔接；
* 松手时按现有 `linePlans` 流程提交整条折线，仍支持原版的交叉器替换等逻辑；
* 其他方块的长按连线行为保持原版不变。

### 3. 确认建造/拆除后退出对应模式

在移动端点击确认（✓，`confirmplace`）提交当前选中的建造或拆除计划后：

* 建造模式：自动取消当前方块选择（`block = null`）并退出放置模式（`mode = none`）；
* 拆除模式：提交所有待拆除计划后自动退出拆除模式（`mode = none`、`block = null`），无需再手动点击锤子按钮切回常态；
* 清理 `selectPlans`、选中状态、连线状态与传送带折线跟踪状态；
* 只影响普通建造/拆除，不影响蓝图/重建确认等原版行为。

### 4. 常驻修复按钮 → 自动重建附近建筑

直接复用原版确认/修复按钮（`confirmplace`）的位置，不再额外新增按钮：

* 该按钮常驻显示：存在待确认计划时显示 ✓（确认建造），否则显示扳手（修复）；
* 点击扳手进入自动修复模式（按钮高亮）；再次点击关闭；
* 复制按钮仍可正常进入示意图选择并复制建筑，但已禁用其切换到原版重建框选模式（`rebuildMode`/`rebuildSelect`）以及借该模式弹出/切换修复按钮的行为；
* 进入修复模式后立即扫描当前镜头附近区域，之后每 0.5 秒扫描一次：
  * 把该区域内玩家队伍已记录的被摧毁建筑重新加入单位建造队列；
  * 把区域内的残骸建筑（`Team.derelict`）自动修复重建；
  * 已在建造队列中的位置会跳过，避免重复刷新队列；
* 不再需要手动框选修复区域；进入修复模式时会自动退出当前放置状态，与放置/拆除模式互斥。

### 5. 蓝图 / 待建任务拖拽改为长按

原版移动端在按下待确认计划（蓝图预览或待建任务计划）时会立刻进入拖拽平移状态，滑动镜头或误触时容易移动整组计划。现在改为：

* 普通按下并拖动不再移动计划，直接滑动仍正常平移镜头；单击计划仍按原版取消该计划；
* 在计划上长按后再拖动，才会整体平移 `selectPlans` 中的非拆除计划（蓝图/待建任务）；
* 长按计划时不会触发原版的手动射击、传送带连线等其他长按逻辑；长按拖拽同样支持多格/整组蓝图整体移动。

## 后续规划



* 功能 5：双击建筑直接进入该建筑的放置模式（连续建造）；

* 功能 6：常态按住拖拽框选建筑，然后选择复制 / 拆除 / 修复（基于 `InputHandler.rebuildArea`、`removeSelection`、`useSchematic` 等接口）。

## 项目结构



```
MindustryMobileTweaks/
├── build.gradle                 # 编译配置，依赖本地 Mindustry core jar + Arc
├── settings.gradle
├── gradle/wrapper/              # Gradle 8.14.1 wrapper
├── gradlew / gradlew.bat
├── mod.hjson                    # Mod 元信息（main: mobiletweaks.MobileTweaksMod）
└── src/mobiletweaks/
    ├── MobileTweaksMod.java     # Mod 入口：init() 中替换 Control.input
    └── MobileTweaksInput.java   # MobileInput 子类：tap() 中实现单击拾取 + 打开菜单
```

## 构建



1. 先构建本地 Mindustry core jar（本仓库 fork，要求 JDK 17+）：



```
cd ..\Mindustry
..\DemoGame\gradlew.bat --no-daemon core:jar
```

产物：`Mindustry/core/build/libs/core-release.jar`。若目录不同，可在下方命令加 `-PmindustryDir=<路径>`。



1. 编译 Mod（自动调用 Android SDK 的 `d8` 生成 `classes.dex` 并打进 jar）：



```
cd ..\MindustryMobileTweaks
.\gradlew.bat --no-daemon build
```



* 需要 Android SDK：环境变量 `ANDROID_HOME` / `ANDROID_SDK_ROOT`，或默认路径 `%LOCALAPPDATA%\Android\Sdk`；SDK 内需有 `build-tools`（含 `d8`）和 `platforms/android-*/android.jar`。

* 产物：`build/libs/MindustryMobileTweaks-0.1.0.jar`，jar 根目录同时含 `mod.hjson`、`mobiletweaks/*.class` 和 `classes.dex`（Android 端 Mod 加载器使用）。

* 没有 Android SDK 时可加 `-PskipDex` 只生成桌面 / 类文件版 jar。

## 安装与测试



* **版本兼容**：目标为 Mindustry v8；`mod.hjson` 声明 `minGameVersion: 154`（v8 对含 Java 代码的 Mod 的最低要求），手机端 build 160.9 满足加载条件（160 >= 154）。

* **桌面端测试**：需在桌面强制开启移动端模式（`Vars.testMobile` 需在 `Vars.init` 前生效，或用启动参数 / 调试环境），否则 `Vars.mobile == false` 不会生效。

* **Android 安装**：直接使用构建出的 `MindustryMobileTweaks-0.1.0.jar`（内含 `classes.dex`），复制到游戏的 `mods/` 目录（例如 Android 的 `Android/data/mindustry.android/files/mods`），重启游戏即可。

* 验证方式：进入一张地图，地面放几座不同分类的建筑，切回空手（未选方块）状态单击建筑，应看到该方块被选中且建造菜单切换到对应分类，再单击地面即可放置。
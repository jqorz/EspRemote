# ESP Remote

自己的一套 ESP RainMaker 远程控制：一个 Jetpack Compose 写的 Android App，加一份跑在 ESP32-C3 上的 4 路开关固件。两者都对接乐鑫的公共 RainMaker 云端，不依赖官方手机 App。

```
esp32-remote/
├── firmware/                  ESP32-C3 固件（ESP-IDF + ESP RainMaker）
├── app/                       Android App（Kotlin + Jetpack Compose）
├── esp-rainmaker/             官方 RainMaker 固件仓库（参考，固件通过相对路径引用它）
└── esp-rainmaker-home-main/   官方手机 App 源码（React Native，只作协议参考，不参与构建）
```

## 固件（`firmware/`）

一个 RainMaker 节点，带 4 个独立的标准 Switch 设备（`Switch1` ~ `Switch4`），每个有“名称”和“电源”两个参数。

| 默认配置（ESP32-C3 SuperMini 类板子） | 值 |
| --- | --- |
| 通道 1 ~ 4 输出（IN1 ~ IN4） | GPIO4、GPIO3、GPIO2、GPIO1，高电平有效，上电全关 |
| 按键 | GPIO9（BOOT 键），短按翻转第 1 路 |
| 长按 3 秒 | 清除 Wi-Fi 配置，重新进入配网模式 |
| 长按 10 秒 | 恢复出厂设置（同时解除账号关联） |
| 状态灯 | GPIO8，低电平点亮；**常亮 = 已连上云端，闪烁 = 未连接** |
| 串口 | UART0（GPIO21/20），115200 |
| Claiming | Assisted Claiming（官方默认），由 App 在配网时中转登记设备 |

### 编译与烧录（VSCode ESP-IDF 插件）

1. 用 VSCode **单独打开 `firmware/` 这个文件夹**（不要打开上一级目录，插件把工作区根目录当作工程目录）。
2. 工程已经生成好 `sdkconfig`，目标就是 `esp32c3`，不需要再 Set Target。
3. 底部工具栏选好串口，点 **Build**，然后 **Flash**、**Monitor**。

第一次给一块用过别的固件的板子烧录时，先执行命令面板里的 **ESP-IDF: Erase Flash** 做一次全片擦除，清掉旧的 NVS 和 claiming 数据，否则可能连不上云端。

### 找 PoP（配网密码）

配网时 App 会要求输入 PoP。打开串口监视器，给设备上电，日志里有一行：

```
Proof of possession (PoP) to enter in the phone app: xxxxxx
```

同一个日志里还有一个二维码，可以直接用 App 扫。

### 改引脚、通道数、Claiming 方式

插件里打开 **SDK Configuration Editor**，进入 “4-Channel Switch Configuration”：

- 通道数（1 ~ 4）、每路的 GPIO（填 -1 表示这一路不接引脚）、输出是否高电平有效；
- 按键 GPIO、短按翻转哪一路、状态灯 GPIO 与极性、状态灯表示“连接状态”还是“输出状态”；
- 节点名称和类型。

Claiming 方式在 “ESP RainMaker Config → Claiming Type”：默认 Assisted Claiming，和官方例程一致，由 App 在配网时中转登记（App 两种都支持）。要改成 Self Claiming（设备联网后自己登记），必须同时把同一菜单里的 **Enable Challenge Response during Provisioning** 关掉。Challenge Response 要求设备已经登记，而 Self Claiming 要联网后才登记，两者同开时新设备会停在 `Could not initialise node`，起不来。

## App（`app/`）

- 用 Android Studio 打开 `app/` 文件夹，直接 Run；或者命令行 `gradlew assembleDebug`，产物在 `app/app/build/outputs/apk/debug/app-debug.apk`。
- 最低 Android 8.0（API 26）。默认连接公共云端 `https://api.rainmaker.espressif.com`。
- 云端地址可以在 `app/app/build.gradle.kts` 里改（`rainmaker.baseUrl`、`rainmaker.claimBaseUrl` 两个属性），用于自建部署。

### 使用

1. **注册**：填邮箱和密码，云端发一封验证码邮件，在 App 里填入后自动登录。
2. **添加设备**：首页右下角“添加设备”，授予“附近设备”和“位置”权限，在列表里选择 `PROV_xxxxxx`，输入 PoP（或直接“扫描二维码”），选择 Wi-Fi 并输入密码，等待完成。
3. **控制**：首页每路一个开关；点节点卡片进入设备页，可以改通道名称、拖滑条、选下拉项、重启、清除 Wi-Fi、恢复出厂设置、检查固件更新、把设备移出账号。

ESP32 只支持 2.4 GHz Wi-Fi。首页每 10 秒刷新一次，也可以手动点右上角刷新。

### 排错

调试版本会把每次云端请求打印到 logcat，标签 `RainMakerApi`，格式是 `方法 地址 -> 状态码（耗时）`，失败时附带云端返回的错误信息。切换开关后，标签 `PendingWrites` 会打印设备过了多久确认新状态；设备 30 秒内没有确认时，开关会退回云端报告的状态。

## 实现说明

- **云端**：经典 RainMaker 节点全部走 REST 接口（`/v1/login2`、`/v1/user/nodes`、`/v1/user/nodes/params` 等），App 不需要 MQTT。接口路径与报文格式对照官方 App 使用的手机 SDK 得出。
- **配网**：复用官方 App 使用的开源库 [esp-idf-provisioning-android](https://github.com/espressif/esp-idf-provisioning-android) 完成 BLE 连接和 Security 0/1/2 会话；RainMaker 特有的 `cloud_user_assoc`、`rmaker_claim`、`ch_resp` 三个端点的 protobuf 报文在 `app/.../provisioning/` 里按固件仓库的 `.proto` 文件手工实现。
- **设备模型**：App 按节点上报的配置动态渲染参数（开关、滑条、下拉、文本、只读），固件以后加参数不需要改 App。

## 验证情况

已验证：

- 固件用 ESP-IDF v6.0.2（VSCode 插件使用的那套）完整编译通过，无警告。
- App 编译通过，零警告；在 Android 16 模拟器上跑过登录失败提示、登录成功、首页开关、设备页各类控件、配网的权限申请与扫描页、退出登录，均无崩溃。其中登录失败和登录成功是对着真实云端和一个本地替身分别验证的。

**没有验证**（手边没有接设备和手机）：

- 固件在真实板子上启动过一次，暴露了 Self Claiming 与 Challenge Response 同开导致节点初始化中止的问题，已改为官方默认组合；改后的固件还没有在真机上跑过。
- BLE 配网全流程（连接、PoP、会话、关联、claiming、下发 Wi-Fi）和相机扫码没有在真机上跑过，只对照官方实现编写。
- 注册收验证码、忘记密码、开始 OTA 这几条路径没有实际走过。

第一次在真机上配网时，如果卡在某一步，把串口日志和 App 的 logcat 发出来即可定位。

## 一处需要知道的事

调研阶段探测云端接口时，有一条注册请求（`POST /v1/user2`）被云端接受，等于给 `nobody-zz-test@example.invalid` 提交了一次注册。该邮箱使用保留域名 `.invalid`，收不到任何邮件，账号会一直停留在“未验证”状态，不影响任何人，但无法撤回。

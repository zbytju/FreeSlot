# 空隙 · FreeSlot

> 隐私优先的 Android 日程闲忙同步伴侣：只同步「什么时候有空」，绝不上传「你在干什么」。

**空隙（FreeSlot）** 读取手机系统日历与手动日程，在**本地完成彻底脱敏**（完全剥离日程标题、地点、备注与参与者），合并重叠并叠加最高优先级临时覆盖规则后，仅将未来 7–30 天内极简的 `busy` / `tentative` 时间段单向推送到你自托管的个人主页或 API 接口，让朋友、同事或合作方随时一眼看清你何时方便约时间，而不泄露任何个人日程细节。

## 核心特性

- **确定性三层本地脱敏引擎**（`ScheduleSanitizerEngine`）：
  1. **系统日历层**：通过 Android `CalendarContract.Instances` 展开系统日历中的重复日程，支持按日历账户勾选；默认自动忽略全天事件、标为空闲的事件、已拒绝邀请，以及**跨天/超长背景日程**（默认 `≥18h`，支持 `12/18/24/48h` 可配或关闭），还支持对任意单条系统日程一键永久屏蔽与恢复。
  2. **课程表节假日与寒暑假自动跳过**（`HolidayCalendarEngine`）：自动识别课程表日历（也支持手动标记任意日历），在法定节假日（内置 2026–2027 放假表 + 自动读取设备系统节假日日历并排除调休补班日）与用户配置的**寒暑假 / 自定义停课区间**内自动跳过课程表日程；普通日历、手动日程与强制覆盖规则照常执行。
  3. **App 内手动日程层**：支持单次日程与每周重复日程，标题仅留存本地。
  4. **最高优先级强制覆盖层**：支持 `强制忙碌` / `强制轻忙` / `强制空闲`（可从已有繁忙块中精准切出空闲时段），重新同步时保留不丢失。
  - 分钟级时间轴合并去重（`busy` 优先于 `tentative`），自动跨午夜切分，上传前严格剥离全部标题与标识。
- **低耗电系统级自动同步**：
  - 无常驻前台 Service；通过 `WorkManager` 的 `ContentUriTrigger` 监听系统日历变更（3–15 秒内自动触发）+ 15/30/60 分钟定时兜底 + 开机自动恢复。
  - 内置 **后台保活自检** 卡片：实时检测电池优化白名单、后台流量状态与系统调度队列，支持一键唤起电池优化放行与启动管理设置。
- **开箱即用的快捷控态**：
  - 应用内一键「忙 1h / 忙 2h / 轻忙 1h / 闲 1h / 闲 2h」临时覆盖并立刻同步。
  - 原生桌面小组件（`FreeSlotWidgetProvider`），在桌面直接查看实时状态或一键切换状态与立即同步。
- **扫码一键绑定自托管服务端**：
  - 零硬编码域名，完全可配置 Sync Endpoint 与独立 Bearer Token。
  - 支持扫描或粘贴标准绑定口令 `freeslot://bind?endpoint=<URL>&token=<TOKEN>&page=<OPTIONAL_PAGE_URL>`，一键完成绑定与首次同步。

## 同步协议规范（可对接任意自托管服务端）

App 使用 `PUT` 请求向你配置的 `Sync Endpoint` 推送 JSON，请求头携带 `Authorization: Bearer <Sync Token>`：

```json
{
  "schemaVersion": 1,
  "timezone": "Asia/Shanghai",
  "utcOffsetMinutes": 480,
  "rangeStart": "2026-12-26",
  "rangeEnd": "2027-01-08",
  "windowDays": 14,
  "activeHours": {
    "start": "08:00",
    "end": "23:00"
  },
  "blocks": [
    {
      "date": "2026-12-26",
      "start": "14:00",
      "end": "15:30",
      "status": "busy"
    },
    {
      "date": "2026-12-26",
      "start": "16:00",
      "end": "17:00",
      "status": "tentative"
    }
  ]
}
```

- 测试连接端点由 `Sync Endpoint` 自动派生（将末尾 `/sync` 替换为 `/ping`），使用 `GET` + 相同 `Bearer Token` 校验连通性。
- 网页端/服务端只需读取该脱敏 JSON，即可在 `activeHours` 活跃时段内自动计算实时状态与连续空闲段，全链路零敏感信息落盘。

## 技术栈与环境要求

- **最低系统版本**：Android 8.0（API 26）及以上（`targetSdk 35` / `compileSdk 37`）
- **核心架构**：Kotlin 2.2 · Jetpack Compose（Material 3）· Room 2.8（KSP）· DataStore · WorkManager · OkHttp · Kotlinx Serialization · ZXing（纯 Java 竖屏扫码，无 Play Services 依赖）

## 本地构建

```bash
# 运行核心引擎单元测试
./gradlew testDebugUnitTest --no-daemon

# 构建 Debug APK
./gradlew assembleDebug --no-daemon

# 构建签名 Release APK（需在项目根目录放置 keystore.properties）
./gradlew assembleRelease --no-daemon
```

`keystore.properties` 示例（已加入 `.gitignore`，切勿提交至版本库）：

```properties
storeFile=../freeslot-release.keystore
storePassword=your_store_password
keyAlias=your_key_alias
keyPassword=your_key_password
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。

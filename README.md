# 空隙 · FreeSlot

> 隐私优先的跨端日程闲忙同步伴侣（Android + macOS）：只共享「什么时候有空」，绝不对外暴露「你在干什么」。

**空隙（FreeSlot）** 由 **Android 手机端** 与 **macOS 桌面伴侣端（`macos/`）** 组成：

- **Android 手机端（`v1.2.3`）**：读取手机系统日历与手动日程，在本地彻底剥离日程标题、地点、备注与参与者，叠加课程表假期自动跳过与最高优先级快捷覆盖，仅将未来 7–30 天内极简的 `busy` / `tentative` 时间块推送至你自托管的个人页面；同时接收来自 macOS 伴侣端提炼的云端私密日程收件箱，自动落盘重要日程到手机系统日历（并在云端由轻忙升级为忙碌时原地同步更新日历忙碌状态）或由你一键确认/编辑/撤销。
- **macOS 伴侣端（`v1.0.0`）**：常驻菜单栏，双通道监听桌面聊天通知，本地 0 Token 预筛过滤闲聊与节日祝福，支持闲时自动切窗 + Apple Vision OCR 定位气泡复制完整长文（息屏自动亮屏抓取并在完成后校验复息屏），调用你自备（BYOK）的大模型 API 结合同会话前后文联想与多日程拆分提炼日程，自动推送至云端闲忙或手机待确认收件箱；同时内置无限量本地 SQLite 群聊归档，随时按群聊与时间段生成 AI 重点总结。

## 核心特性

### Android 端（`app/`）

- **确定性三层本地脱敏引擎**（`ScheduleSanitizerEngine`）：
  1. **系统日历层**：展开重复日程，支持按日历账户勾选；自动忽略全天事件、标为空闲的事件、已拒绝邀请及跨天/超长背景日程（默认 `≥18h`，可配 `12/18/24/48h` 或关闭），支持对任意单条系统日程一键永久屏蔽与恢复。
  2. **课程表节假日与寒暑假自动跳过**（`HolidayCalendarEngine`）：自动识别或手动标记课程表日历，在法定节假日（含排除调休补班日）与用户自定义寒暑假/停课区间内自动跳过课表日程，普通日历、手动日程与覆盖规则照常执行。
  3. **手动日程与最高优先级覆盖层**：支持单次/周重复手动日程及 `强制忙碌` / `强制轻忙` / `强制空闲` 覆盖，跨午夜自动切分，上传前严格剥离全部标题与私密信息。
- **AI 云端私密收件箱与系统日历写回**：
  - 自动拉取 macOS 端提炼的私密收件箱：对高置信度重要日程（`auto_confirmed`）执行**手机日历近重复预检**后静默写入系统日历并弹可撤销通知；对不确定是否参加的活动（`pending`）在「待确认」Tab 展示，支持「确认添加（写系统日历 + 立刻同步云端）」「编辑后添加」「忽略」与一键「撤销」。
- **后台防杀轻守护与高频收件箱快检**：
  - 内置可选（默认开启）的轻量静默前台守护服务（`IMPORTANCE_MIN` 静默通知、`foregroundServiceType="specialUse"`、`START_STICKY` + 划卡自愈拉活 + 可选隐藏最近任务卡片），配合每 2–10 分钟仅百字节的 `/api/schedule/ping` 心跳快检与实时 `CalendarContract` 监听，绕过部分系统后台调度延迟，兼顾低功耗与分钟级同步。
  - 同时保留 `WorkManager` 定时与开机自恢复兜底，并在「同步」页提供「后台防杀与保活自检」面板。
- **快捷控态、桌面小组件与扫码绑定**：
  - 支持应用内与桌面小组件一键「忙 1h / 闲 1h / 立即同步」；零硬编码域名，支持扫描或粘贴 `freeslot://bind?...` 口令一键绑定自托管服务端。

### macOS 伴侣端（`macos/`）

- **双通道通知捕获 & 0 Token 本地预筛**：
  - 结合 `AXObserver` 事件监听与系统通知库增量读取，断点续抓不漏条；内置中英文日程/时间线索预筛、黑白名单、节日祝福/日常寒暄 0 Token 拦截，大幅节省 Token 与免打扰。
- **长文/图片自动补抓与息屏自动恢复**：
  - 遇到被系统截断的长通知或上下文关联图片通知时，进入串行任务队列等待键鼠空闲后自动唤起桌面微信窗口、定位会话并以本机 Apple Vision OCR 识别气泡右键复制完整正文，同步还原剪贴板与前序窗口；若显示器处于无密码息屏态，自动临时唤醒抓完并在完成后释放唤醒锁、带校验重试自动复息屏。
- **多厂商 BYOK AI 提炼、前后文联想与多日程拆分**：
  - 内置 DeepSeek / Gemini / OpenAI / 本地 Ollama 等预设，所有配置与历史均以 `0600` 权限本地保存。
  - 自动附带同一会话前 2 条 + 后 2 条（可配补齐窗口）上下文做前后文联想；支持跨年日期自动纠偏、单条长通知多日程独立拆分与近重复合并；严格区分「是否必去（`action`）」与「忙碌程度（`slotStatus`）」，竞赛/考试/面试/会议等高专注日程绝不误标为轻忙。
- **无限量本地 SQLite 群聊归档与按时段 AI 总结**：
  - 所有捕获的聊天通知自动沉淀至本地 SQLite WAL 数据库（无条数上限、不过期），在「群聊总结」工作台可按群聊与快捷/自定义时间段一键生成结构化 Markdown 总结，并支持将总结结果一键「提炼日程上云」。

## 开放同步协议（可对接任意自托管服务端）

- **闲忙脱敏同步**：`PUT <Sync Endpoint>`（`Authorization: Bearer <Sync Token>`），仅上传脱敏时间块 JSON：

```json
{
  "schemaVersion": 1,
  "timezone": "Asia/Shanghai",
  "utcOffsetMinutes": 480,
  "rangeStart": "2027-01-01",
  "rangeEnd": "2027-01-14",
  "windowDays": 14,
  "activeHours": { "start": "08:00", "end": "23:00" },
  "blocks": [
    { "date": "2027-01-03", "start": "18:30", "end": "22:00", "status": "busy" },
    { "date": "2027-01-04", "start": "16:00", "end": "17:00", "status": "tentative" }
  ]
}
```

- **轻量心跳与私密收件箱**（由 `Sync Endpoint` 自动派生）：
  - `GET .../ping`：校验连通性并返回 `pendingInboxCount` 与 `autoConfirmedPendingPhoneCount`，供移动端百字节快检按需拉取。
  - `GET/POST .../inbox` 与 `POST .../inbox/<id>/action`：macOS 伴侣端写入私密提炼结果、Android 端拉取并回报 `accept` / `dismiss` / `revert` / `ack_phone_sync`；公网日程页永远只渲染剥离标题后的时间块。

## 技术栈与本地构建

### Android 端（Android 8.0+ / API 26+，`targetSdk 35`）

```bash
# 运行核心引擎单元测试
./gradlew testDebugUnitTest --no-daemon

# 构建签名 Release APK（需在项目根目录放置 keystore.properties，勿提交至仓库）
./gradlew assembleRelease --no-daemon
```

### macOS 端（macOS 13.0+，纯 SwiftPM 5.10 无 Xcode 构建）

```bash
cd macos

# 运行核心自测
swift run FreeSlotCoreSelfTest

# 构建通用二进制（arm64 + x86_64）发布包
SIGN_IDENTITY="-" bash scripts/build-app.sh --universal

# 本地开发安装（自动优先使用钥匙串内 *Local Dev* 本地开发证书以保留 TCC 权限）
bash scripts/build-app.sh --install --launch
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。

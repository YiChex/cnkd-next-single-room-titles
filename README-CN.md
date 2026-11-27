# CNKD NEXT 单房间称号插件

版本 1.0.0，要求带 player-presentation 的配套宿主。通过公开的 player-presentation API 设置战役室名单中的称号、昵称与原版颜色，也提供本地核准的段位标签。插件不保存网站账号，也不会改变对局结果。

**兼容性**：2.3.2 的 API 同样标为 1.3.0，但只有统计能力，无法直接运行称号插件。本项目随附提供外观能力的 SDK 和工具。配套宿主沿用 11 月 23 日原生协议验收构建。

## 仓库内容

- src/main 包含完整 V2 插件和按 UID 隔离的标题样式存储。
- src/test/TitleStoreTest.java 验证文本过滤、授权到期、样式修订、权限资格、审计、原子回滚和损坏文件拒绝。
- libs/server-plugin-api-1.3.0.jar 是本项目编译依赖。
- docs/PROJECT-PLAN-CN.md 与 docs/VALIDATION-CN.md 记录设计、协议测试和验收边界。

仓库只包含此插件模块，不重复打包完整服务端或运行数据。

## 构建与验证

使用 JDK 17 和仓库 Gradle Wrapper：

~~~~powershell
.gradlew.bat clean check jar --no-daemon
~~~~

JAR 输出到 build/libs/cnkd-next-single-room-titles-1.0.0.jar。用目标宿主配套的插件工具进行检查：

~~~~powershell
java -jar tools/cnkd-plugin-tool.jar validate .uildlibscnkd-next-single-room-titles-1.0.0.jar --server-api 1.3.0
java -jar tools/cnkd-plugin-tool.jar matrix <测试服完整 data/plugins 目录> --server-api 1.3.0
~~~~

插件在隔离插件锁模式中的验证记录包含原版 TCP 176 外观和开局还原夹具。PC／安卓图形界面及长时性能仍需要真实玩家验收。

## 安装

1. 下载本仓库 Release 中的配套宿主 JAR，在隔离副本中使用现有合法游戏运行资源。
2. 停服备份 data/plugins 和 plugin-lock.json。将插件 JAR 放到 data/plugins。
3. 对实际启用的全部插件一起检查矩阵并生成新批准锁，保留 EIRS 等既有插件。
4. 启动后确认插件状态 ACTIVE，再执行 titles status。

默认外观总开关为关闭，自助范围 OFF。配置存放在 data/plugins/data/cnkd.single-room-titles/titles.properties，不会随 JAR 提交。

## 玩家设置

- .ch 查看状态；.ch set <称号>、.ch reset 管理个人称号。
- .ch use self/admin/auto 选择已获授权的外观来源。
- .ch nick <昵称> 或 .ch nick - 设定专属昵称或恢复原昵称。
- .ch color <名单色> <聊天色> 设置原版 0–9 色号，auto 使用回退色。
- .ch hide/show 隐藏或显示个人和管理员前缀。
- .dw hide/show 独立控制段位前缀。

## 管理命令

所有写操作先用 titles preview <动作和参数> -- <原因> 预览，在 60 秒内使用确认码执行 titles apply <确认码>。预览绑定目标 UID 和当前修订，配置变化或重复提交会使旧预览失效。

titles players 查看在线 UID 引用，titles inspect <目标> 查看生效外观，titles styles、titles status 与 titles audit 查看样式、状态和审计。支持授予/撤销限时或永久称号样式、冻结、颜色、段位标签、昵称回退和配置回滚。完整语法见项目计划文档。

授权按玩家 UID 保存，不使用昵称或 IP 合并身份。段位标签需由本地管理员核准，本版本不连接排位网站，也不参与服务器经济、队伍和胜负计算。

## 回滚

停服后移除插件 JAR，并使用插件工具对剩余插件重新生成完整锁。需要恢复外观数据时保留插件私有目录或由服主备份还原。切勿用空锁覆盖其他插件的批准项。

---
doc_id: KIRA-PLUGIN-CATALOG
title: default-assets 系统公共资源速查表（SysAsset Catalog）
status: As-Built
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 默认资源目录清单 (`:default-assets` / `SysAsset`)

本文件定义框架 `:default-assets` 模块向所有编译期插件公开的默认资源契约（`docs/PLAN.md` 第 7.2、7.3、7.4 节）。

## 契约稳定性与边界规则

1. **类型安全访问**：插件统一通过 `ctx.assets.sys(SysAsset.*)` 获取 `AssetRef`，写错名称直接编译失败。
2. **禁止 `material-icons-extended`**：所有通用图标均从 Google Material Symbols (Apache-2.0) 精选并在构建期经 `Svg2Vector` 转为 `VectorDrawable`（前缀 `sys_`），支持深浅色主题与 `tint` 着色。
3. **前向兼容**：已发布的 `SysAsset` 键永不物理删除；未来如需替换仅标记 `@Deprecated`。
4. **零自带资源可用性**：插件即使不携带任何 `src/main/plugin-assets/` 文件，仅凭本清单与 `PluginDefaultAvatar` 首字自动文字图标即可构建完整界面（由 `plugin-sample` 持续验证）。

---

## 1. 通用矢量图标 (`SysAsset.Icon.*`，共 90 项)

| 类别 | Kotlin 访问键 | 底层资源标识 (`sys_*`) | 用途说明 |
|---|---|---|---|
| 导航 | `SysAsset.Icon.Back` | `sys_icon_back` | 返回上一级 |
| 导航 | `SysAsset.Icon.Close` | `sys_icon_close` | 关闭弹窗或面板 |
| 导航 | `SysAsset.Icon.Menu` | `sys_icon_menu` | 展开导航菜单 |
| 导航 | `SysAsset.Icon.ChevronRight` | `sys_icon_chevron_right` | 向右进入详情 |
| 导航 | `SysAsset.Icon.ChevronDown` | `sys_icon_chevron_down` | 向下展开折叠项 |
| 导航 | `SysAsset.Icon.ExpandLess` | `sys_icon_expand_less` | 向上收起折叠项 |
| 导航 | `SysAsset.Icon.Home` | `sys_icon_home` | 返回主页 |
| 导航 | `SysAsset.Icon.ArrowUpward` | `sys_icon_arrow_upward` | 回到顶部/向上 |
| 导航 | `SysAsset.Icon.ArrowForward` | `sys_icon_arrow_forward` | 向前跳转 |
| 导航 | `SysAsset.Icon.MoreVert` | `sys_icon_more_vert` | 纵向更多操作 |
| 导航 | `SysAsset.Icon.MoreHoriz` | `sys_icon_more_horiz` | 横向更多操作 |
| 导航 | `SysAsset.Icon.OpenInNew` | `sys_icon_open_in_new` | 在新视图中打开 |
| 增删改 | `SysAsset.Icon.Add` | `sys_icon_add` | 新增条目 |
| 增删改 | `SysAsset.Icon.Edit` | `sys_icon_edit` | 编辑内容 |
| 增删改 | `SysAsset.Icon.Delete` | `sys_icon_delete` | 删除条目 |
| 增删改 | `SysAsset.Icon.Save` | `sys_icon_save` | 保存修改 |
| 增删改 | `SysAsset.Icon.Check` | `sys_icon_check` | 确认勾选 |
| 增删改 | `SysAsset.Icon.Cancel` | `sys_icon_cancel` | 取消或清空 |
| 增删改 | `SysAsset.Icon.Copy` | `sys_icon_copy` | 复制到剪贴板 |
| 增删改 | `SysAsset.Icon.Paste` | `sys_icon_paste` | 从剪贴板粘贴 |
| 增删改 | `SysAsset.Icon.Undo` | `sys_icon_undo` | 撤销上一步 |
| 增删改 | `SysAsset.Icon.Redo` | `sys_icon_redo` | 重做操作 |
| 增删改 | `SysAsset.Icon.Archive` | `sys_icon_archive` | 归档条目 |
| 增删改 | `SysAsset.Icon.Unarchive` | `sys_icon_unarchive` | 取消归档 |
| 搜索与筛选 | `SysAsset.Icon.Search` | `sys_icon_search` | 搜索关键字 |
| 搜索与筛选 | `SysAsset.Icon.Sort` | `sys_icon_sort` | 列表排序 |
| 搜索与筛选 | `SysAsset.Icon.FilterList` | `sys_icon_filter_list` | 条件筛选 |
| 搜索与筛选 | `SysAsset.Icon.Tune` | `sys_icon_tune` | 精细参数调节 |
| 搜索与筛选 | `SysAsset.Icon.GridView` | `sys_icon_grid_view` | 网格视图切换 |
| 搜索与筛选 | `SysAsset.Icon.ViewList` | `sys_icon_view_list` | 列表视图切换 |
| 搜索与筛选 | `SysAsset.Icon.Bookmark` | `sys_icon_bookmark` | 收藏书签 |
| 搜索与筛选 | `SysAsset.Icon.Star` | `sys_icon_star` | 星标重要项 |
| 搜索与筛选 | `SysAsset.Icon.Label` | `sys_icon_label` | 分类标签 |
| 搜索与筛选 | `SysAsset.Icon.Pin` | `sys_icon_pin` | 置顶固定 |
| 分享与导入导出 | `SysAsset.Icon.Share` | `sys_icon_share` | 通过本机 FileProvider 分享 |
| 分享与导入导出 | `SysAsset.Icon.Download` | `sys_icon_download` | 导出保存到本地 |
| 分享与导入导出 | `SysAsset.Icon.Upload` | `sys_icon_upload` | 从本地导入文件 |
| 分享与导入导出 | `SysAsset.Icon.QrCode` | `sys_icon_qr_code` | 二维码离线交换 |
| 分享与导入导出 | `SysAsset.Icon.Link` | `sys_icon_link` | 内部路由引用 |
| 分享与导入导出 | `SysAsset.Icon.Attachment` | `sys_icon_attachment` | 附件关联 |
| 分享与导入导出 | `SysAsset.Icon.FolderOpen` | `sys_icon_folder_open` | 选择文档目录 |
| 分享与导入导出 | `SysAsset.Icon.CloudOff` | `sys_icon_cloud_off` | 纯离线无云端状态 |
| 设置与安全 | `SysAsset.Icon.Settings` | `sys_icon_settings` | 系统与模块设置 |
| 设置与安全 | `SysAsset.Icon.Lock` | `sys_icon_lock` | 应用锁已锁定 |
| 设置与安全 | `SysAsset.Icon.LockOpen` | `sys_icon_lock_open` | 应用锁已解锁 |
| 设置与安全 | `SysAsset.Icon.Fingerprint` | `sys_icon_fingerprint` | 生物识别验证 |
| 设置与安全 | `SysAsset.Icon.Shield` | `sys_icon_shield` | 安全隔离防护 |
| 设置与安全 | `SysAsset.Icon.Key` | `sys_icon_key` | 硬件信封密钥 |
| 设置与安全 | `SysAsset.Icon.Visibility` | `sys_icon_visibility` | 显示敏感内容 |
| 设置与安全 | `SysAsset.Icon.VisibilityOff` | `sys_icon_visibility_off` | 隐藏敏感内容 |
| 设置与安全 | `SysAsset.Icon.Verified` | `sys_icon_verified` | 完整性校验通过 |
| 设置与安全 | `SysAsset.Icon.Restore` | `sys_icon_restore` | 从备份快照恢复 |
| 设置与安全 | `SysAsset.Icon.Backup` | `sys_icon_backup` | 加密冷备/热备 |
| 设置与安全 | `SysAsset.Icon.History` | `sys_icon_history` | 历史快照与操作记录 |
| 设置与安全 | `SysAsset.Icon.Memory` | `sys_icon_memory` | 显存与内存缓存监控 |
| 设置与安全 | `SysAsset.Icon.Speed` | `sys_icon_speed` | 帧率与性能档位 |
| 设置与安全 | `SysAsset.Icon.DarkMode` | `sys_icon_dark_mode` | 深空暗色主题 |
| 设置与安全 | `SysAsset.Icon.LightMode` | `sys_icon_light_mode` | 明亮日间主题 |
| 状态提示 | `SysAsset.Icon.Info` | `sys_icon_info` | 信息说明 |
| 状态提示 | `SysAsset.Icon.Warning` | `sys_icon_warning` | 风险预警提示 |
| 状态提示 | `SysAsset.Icon.Error` | `sys_icon_error` | 异常或错误 |
| 状态提示 | `SysAsset.Icon.CheckCircle` | `sys_icon_check_circle` | 操作完成通过 |
| 状态提示 | `SysAsset.Icon.Help` | `sys_icon_help` | 帮助与指引 |
| 状态提示 | `SysAsset.Icon.Notifications` | `sys_icon_notifications` | 本地通知开启 |
| 状态提示 | `SysAsset.Icon.NotificationsOff` | `sys_icon_notifications_off` | 本地通知静音 |
| 状态提示 | `SysAsset.Icon.Schedule` | `sys_icon_schedule` | 可延迟定时计划 |
| 状态提示 | `SysAsset.Icon.Alarm` | `sys_icon_alarm` | 精确闹钟提醒 |
| 状态提示 | `SysAsset.Icon.Bolt` | `sys_icon_bolt` | 按需瞬时激活 |
| 状态提示 | `SysAsset.Icon.BugReport` | `sys_icon_bug_report` | 崩溃归因诊断 |
| 状态提示 | `SysAsset.Icon.Healing` | `sys_icon_healing` | 安全模式与隔离恢复 |
| 常见文件与媒体类型 | `SysAsset.Icon.Description` | `sys_icon_description` | 文本文档 |
| 常见文件与媒体类型 | `SysAsset.Icon.Image` | `sys_icon_image` | 静态位图或插图 |
| 常见文件与媒体类型 | `SysAsset.Icon.Movie` | `sys_icon_movie` | 动态影像媒体 |
| 常见文件与媒体类型 | `SysAsset.Icon.AudioTrack` | `sys_icon_audio_track` | 音频资源 (D-04 预留) |
| 常见文件与媒体类型 | `SysAsset.Icon.Code` | `sys_icon_code` | HTML/脚本模板 |
| 常见文件与媒体类型 | `SysAsset.Icon.TableChart` | `sys_icon_table_chart` | 结构化数据表/CSV |
| 常见文件与媒体类型 | `SysAsset.Icon.PictureAsPdf` | `sys_icon_picture_as_pdf` | 便携文档归档 |
| 常见文件与媒体类型 | `SysAsset.Icon.Folder` | `sys_icon_folder` | 加密存储子目录 |
| 常见文件与媒体类型 | `SysAsset.Icon.Inventory` | `sys_icon_inventory` | 打包资源清单 |
| 常见文件与媒体类型 | `SysAsset.Icon.Camera` | `sys_icon_camera` | 相机采集媒体 |
| 常见文件与媒体类型 | `SysAsset.Icon.PhotoLibrary` | `sys_icon_photo_library` | Photo Picker 相册导入 |
| 常见文件与媒体类型 | `SysAsset.Icon.Animation` | `sys_icon_animation` | Lottie/精灵帧动效 |
| 天文台与通用视觉 | `SysAsset.Icon.Explore` | `sys_icon_explore` | 星盘方位探索 |
| 天文台与通用视觉 | `SysAsset.Icon.AutoAwesome` | `sys_icon_auto_awesome` | 双星/星芒高亮 |
| 天文台与通用视觉 | `SysAsset.Icon.Flare` | `sys_icon_flare` | 十字衍射星芒 |
| 天文台与通用视觉 | `SysAsset.Icon.Timelapse` | `sys_icon_timelapse` | 历元与星轨流逝 |
| 天文台与通用视觉 | `SysAsset.Icon.CalendarToday` | `sys_icon_calendar_today` | 观测日期记录 |
| 天文台与通用视觉 | `SysAsset.Icon.PersonOff` | `sys_icon_person_off` | 免账户本地主权标识 |
| 天文台与通用视觉 | `SysAsset.Icon.Layers` | `sys_icon_layers` | 视差与图层叠加 |
| 天文台与通用视觉 | `SysAsset.Icon.Refresh` | `sys_icon_refresh` | 重新加载或刷新 |

## 2. 状态插画 (`SysAsset.Illustration.*`，共 6 项)

| Kotlin 访问键 | 底层资源标识 (`sys_*`) | 说明 |
|---|---|---|
| `SysAsset.Illustration.Empty` | `sys_ill_empty` | 空状态插画 |
| `SysAsset.Illustration.LoadFailed` | `sys_ill_load_failed` | 加载失败插画 |
| `SysAsset.Illustration.NoPermission` | `sys_ill_no_permission` | 没有权限插画 |
| `SysAsset.Illustration.NoData` | `sys_ill_no_data` | 没有数据插画 |
| `SysAsset.Illustration.SafeMode` | `sys_ill_safe_mode` | 安全模式插画 |
| `SysAsset.Illustration.Offline` | `sys_ill_offline` | 离线状态插画 (D-01 预留) |

## 3. 标准占位图 (`SysAsset.Placeholder.*`，共 4 项 + 首字自动图标)

| Kotlin 访问键 / 组件 | 底层资源标识 (`sys_*`) | 说明 |
|---|---|---|
| `SysAsset.Placeholder.ImageLoading` | `sys_ph_image_loading` | 图片加载中占位图 |
| `SysAsset.Placeholder.ImageBroken` | `sys_ph_image_broken` | 图片加载失败占位图 |
| `SysAsset.Placeholder.AvatarDefault` | `sys_ph_avatar_default` | 默认观测者头像 |
| `SysAsset.Placeholder.PluginDefault` | `sys_ph_plugin_default` | 插件默认几何图标 |
| `PluginDefaultAvatar(displayName, iconRef = null)` | Compose 原生绘制 | 插件未提供自有图标时自动提取名称首字生成圆角徽章 |

## 4. 反馈矢量动效 (`SysAsset.Feedback.*`，Lottie JSON，共 3 项)

| Kotlin 访问键 | 打包路径 (`assets/sys/anim/*`) | 说明 |
|---|---|---|
| `SysAsset.Feedback.Loading` | `assets/sys/anim/anim_loading.json` | 环形加载动效（配合 `LottieAsset` 使用） |
| `SysAsset.Feedback.Success` | `assets/sys/anim/anim_success.json` | 操作成功对勾动效 |
| `SysAsset.Feedback.Failure` | `assets/sys/anim/anim_failure.json` | 操作失败警示动效 |

## 5. 通知单色小图标 (`SysAsset.Notification.*`，共 1 项)

| Kotlin 访问键 | 底层资源标识 | 说明 |
|---|---|---|
| `SysAsset.Notification.SmallStatus` | `sys_ic_stat_notify` | Android 状态栏通知纯白单色剪影小图标 |

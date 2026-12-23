# 质量管理 · QC 项目审核与汇总

适用版本：独立 yudao-module-quality 和 Web 端 quality 目录。随 yudao-server 一起部署，不新增服务，不连接 NAS。运行前需具备基础数据项目号、用户、字典、菜单及 infra 流水号表（含 built_in、format_template、reset_cycle）。

## 投产前核对

1. **不接续旧号。** 每个项目在本系统首次确认从 P001 开始，不扫描历史 Word，不导入末号。若旧文件已有相同编号，分开存放以防覆盖。下载、修订、作废都不重置序列。P999 后提示人工核定。
2. **受控表单**。用户提供文件名为 V6，原件页眉为 FORM-LB-016B-V5，生效日期 2020-10-30。settings.xml 中 edit=readOnly、enforcement=0，未强制只读。应用原样保留页眉与保护配置，使用前由模板负责人确认。模板路径为 yudao-module-quality/src/main/resources/templates/quality/review/v6/report.docx。严禁直接覆盖旧模板，升级时增加版本和渲染器，按版本路由并回归历史下载。
3. 项目号来源为共享 reagent_item。发号规则编码和已发完整编号在本地参考库受全局唯一约束，本版选择一个发号租户。平台绑定、审核记录、事件、查询及统计按租户隔离。不要为多个租户重复配置相同规则。
4. 先备份目标库。所有脚本位于 sql/postgresql/增量。核对 system_menu_seq、system_role_menu_seq、system_dict_type_seq、system_dict_data_seq、infra_number_rule_seq 等序列没有落后，检查 2026-12-23-quality-check.sql 前两条查询。重复项目号先确认权威项目，不自动合并。

## 逐条回复及月报升级

已有环境先重新执行 2026-12-23-quality.sql，为 quality_finding 幂等增加可空 reply 列。原记录继续可读，历史未填写的回复为空。已配置权限时无需重做授权。列表“编辑回复”打开后定位首条未回复项，补录后保存生效。仍保留线下整改与签字。

已确认报告直接修改保存，需同时有 revise 和 confirm 权限。打开和关闭表单不写库，保存后原编号不变，更新版本与统计。修改原因选填。

报告下载菜单提供 Word 和 PDF，复用下载权限。A、B 仅有是和否，未审核记录本时允许留空。

明细查询统一使用顶部筛选。勾选可跨页保留，重新查询或重置时清空。勾选导出通过 POST /quality/statistics/export 传入 selectedFindings（版本 ID 与发现序号用冒号拼接），仍按筛选和权限取交集。

导出时可通过 sheets 逗号分隔选择 monthly、summary、findings、reports，明细模式仅支持 monthly 和 findings。省略时默认全选。完整 Excel 首张“统计”按样表合并，描述与回复逐行对应；后附质量指标汇总、发现项明细和审核清单。D 列为错误数量，E 列为报告数量。完整导出统计对应类别全部审核报告，含无发现报告。明细和勾选导出按命中的报告去重。同一报告在同一类别只算一份。单独导出明细只包含统计与明细。Word 每项描述之后输出该项回复，空白可线下补写。

## 安装

1. 执行 2026-12-23-quality.sql 创建表、菜单和平台字典。核对免疫、基因、流式是否满足实际需要。按字典管理维护后续平台。
2. 在同一数据库会话中设置 quality.tenant_id 为真实租户 ID，可选 quality.role_id 为该租户拥有全部数据范围的质量负责人角色。然后执行 2026-12-23-quality-grant.sql。以下仅为参数示例，替换尖括号内容后执行。

~~~sql
SET quality.tenant_id = '<发号租户ID>';
-- 仅需自动授权全功能负责人时执行下一行
-- SET quality.role_id = '<负责人角色ID>';
~~~

脚本检查发号规则、套餐和角色。省略角色时不自动给业务角色授权。独立套餐原权限保留，若多人共用套餐，脚本会停止以免给其他租户扩权。按企业现有套餐管理流程先隔离目标授权。角色授权后刷新权限缓存并重新登录。

3. 后端根目录构建 mvn -pl yudao-server -am -DskipTests package，Web 端按目标环境现有命令构建。按正常发布顺序部署。完成后执行 2026-12-23-quality-check.sql，默认 17 项菜单及按钮，最后两条查询预期零行。
4. 首次上线先核对项目选择、SD/QC 人员和平台字典。项目绑定平台后在后续报告中只读。不能将有发现报告数按分类直接加总。首页按发送 SD 日期归月，修订跨月后两个月都会变化。

## 权限建议

- QC 录入人员分配质量管理和 QC项目审核，quality:review 下 query、create、update、delete、confirm、revise、history、download。仅本人创建记录。另需系统现有人员选择器所需的人员查询权限。
- 质量负责人可额外授予 void、correct-platform、manage。manage 和全数据范围同时满足才扩大到租户内全部记录；否则按本人。无权更正全部受影响记录时不开放项目平台纠错。
- 报表分配 quality:statistics:query，导出另授 export，全租户统计另授 manage 且需全数据范围。统计权限本身不提供 Word 和历史权限。只授统计时不要授予项目审核菜单。
- 如需回退，先停用写入与菜单，回退 Web 和服务版本，保留报告、版本、计数、平台与事件表。不能删除已用号重新起算。

## 测试与验收

- 单元测试位于 QualityFlowTest、NumberRuleServiceTest。PostgreSQL 流程测试仅在 QC_TEST_URL 指向本机一次性空测试库时执行。先按上文初始化表结构并为测试租户 1 安装规则。测试使用 postgres 用户、空测试密码和回环地址，仅限隔离环境，严禁指向实际业务库。每次使用新的测试库。QC_TEST_OUTPUT 可指定已有样件输出目录。
- 后端执行 mvn -pl yudao-module-quality -am "-Dtest=Quality*,NumberRuleServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test。Web 端执行 pnpm ts:check 和 pnpm exec eslint src/api/quality src/views/quality。
- 测试环境以普通 QC、另一名 QC、负责人、纯统计用户分别登录。核验草稿不入账、并发首号、修订前后差异、跨月重算、历史文件、作废、下钻、下载权限和空数据。用 Word 打印预览核对 7/15 工作日、复选框、分页、页眉签字栏。样例 3 份审核中 2 份有发现，共 5 条，Excel 明细 5 行、清单 3 行。
- 当前服务使用 JDBC 显式限定租户。报告版本 data 存储完整表单和姓名快照，确认时另将审核内容及发现逐条写入统计表。草稿与正式版互不覆盖。日期、表单值、行 UUID 通过 API 的 form 对象传递。正式编号使用项目范围计数，公共规则行 last_no 不代表各项目末号。

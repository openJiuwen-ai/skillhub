# 专家与专家团：资产模板与统一交接 Schema 约定（推荐）

> 说明：本文为社区实践约定（非 Hub 强制校验项）。Agentic Hub 对专家（`agent_template`）/ 专家团（`agent_group`）只做包结构与安全校验，不读 `persona` / JSON 内容；以下约定便于多团队资产互相复用、便于编排器（如 JiuwenSwarm / WorkSwarm Leader）统一解析交接结果。

## 1. 专家（Expert，`package_type: agent_template`）

推荐目录结构：

```text
legal-case-reviewer/
├── manifest.json            # 必填：version / package_type: "agent_template" / name / description
├── persona/
│   └── legal-case-reviewer.md   # 角色设定、能力范围、硬约束
├── skills/                  # 可选：依赖的 Skill 目录（dir + mode）
├── tools/                   # 可选：工具声明
├── examples/
│   ├── input.json           # 最小输入示例
│   └── output.json          # 结构化输出示例
├── README.md                # 可选：详情描述（detail_desc）
└── LICENSE
```

`manifest.json` 最小示例：

```json
{
  "version": "1.0.0",
  "package_type": "agent_template",
  "name": "legal-case-reviewer",
  "description": "刑侦卷宗法制审核专家：六维审阅卷宗摘要并输出结构化问题清单。",
  "persona": { "dir": "persona" }
}
```

### 高风险领域护栏建议

对法制审核、合规、医疗等高风险场景，建议在 `persona` 与输出 Schema 中同时声明：

```json
{
  "human_review_required": true,
  "not_a_conclusion": true,
  "disclaimer": "AI 输出仅作辅助，不构成鉴定意见、测谎结论或定罪结论，须由具备资质的人员复核。"
}
```

并在输出中发现项显式给出 `confidence`（0~1）与 `basis`（可回溯的依据/引用）。

## 2. 专家团（Expert Team，`package_type: agent_group`）

推荐目录结构（与 `Agent资产.md` 专家团字段对应）：

```text
case-six-dim-team/
├── manifest.json            # 必填：version / package_type: "agent_group" / name / description
├── agents/
│   ├── leader/
│   │   ├── manifest.json
│   │   └── AGENT.md         # 汇总、去重、置信度校准与报告模板
│   └── <member>/            # 每个成员：manifest.json + persona.md
├── skills/                  # 可选：团队共享 Skill（如 dossier-six-dim-review/SKILL.md）
├── examples/
│   ├── handoff_example.json # 单个成员的交接结果示例
│   └── final_report_example.md
├── README.md
└── LICENSE
```

`manifest.json` 最小示例：

```json
{
  "version": "1.0.0",
  "package_type": "agent_group",
  "name": "case-six-dim-team",
  "description": "法制科长 Lead + 6 名领域专家并行审查、统一交接 Schema 并汇总报告。",
  "instruction": "Lead 分派任务给成员，汇总成员交接结果并去重、校准置信度。",
  "agents": ["leader", "procedure-reviewer", "evidence-reviewer", "deadline-reviewer",
             "document-reviewer", "consistency-reviewer", "seven-w-reviewer"]
}
```

约定：

- `agents[]` 每项为不含路径分隔符的名字，建议与 `agents/<name>/` 目录名一致；
- 建议至少包含 `leader` 成员负责合并去重与最终报告；
- 成员间通信统一使用下方 handoff JSON，避免各自自定义字段导致编排器无法聚合。

## 3. 统一交接 Schema（handoff JSON，推荐）

成员 → Leader 的单次交接：

```json
{
  "role": "procedure-reviewer",
  "dimension": "procedure",
  "findings": [
    {
      "dimension": "procedure",
      "severity": "high",
      "issue": "立案决定书状态为 DRAFT，但案件已处于已移送状态",
      "basis": "文书清单；立案决定书 · A2026-00001",
      "suggestion": "立即补签立案决定书或修正案件状态",
      "confidence": 0.92
    }
  ],
  "notes": "材料不足处已如实说明",
  "confidence": 0.9,
  "human_review_required": true
}
```

字段约定：

| 字段 | 类型 | 说明 |
|------|------|------|
| `role` | string | 成员角色 id（与 `agents[]` 对应，唯一） |
| `dimension` | string | 审查维度（如 procedure / evidence / deadline / document / consistency / seven-w 等，可自定义） |
| `findings[]` | array | 发现项；空数组合法（表示未发现问题） |
| `findings[].severity` | string | 建议取值 `high` / `medium` / `low`（或 `critical`） |
| `findings[].issue` | string | 问题描述（不含定性/定罪结论） |
| `findings[].basis` | string | 依据（证据编号、文书名、条目可回溯） |
| `findings[].suggestion` | string | 补正/整改建议 |
| `findings[].confidence` | number | 0~1 |
| `notes` | string | 材料不足/未能核验的说明 |
| `confidence` | number | 本角色整体置信度 |
| `human_review_required` | boolean | 高风险领域建议固定为 `true` |

Leader 汇总报告建议包含：各维度发现列表（按严重度排序）、去重合并后的最终发现、每条发现的 `basis` 引用与 `confidence`、以及“须人工复核”免责声明。

## 4. 参考实现

- Expert：`legal-case-reviewer`（六维法制审核专家，含 `persona/`、`examples/input.json`、`examples/output.json`，输出固定含 `human_review_required: true`）
- Expert Team：`case-six-dim-team`（`leader` + 6 名领域专家，含 `examples/handoff_example.json` 与 `examples/final_report_example.md`，与 SwarmSkill `dossier-six-dim-review` 角色一致）

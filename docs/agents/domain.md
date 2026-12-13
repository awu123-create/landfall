# 领域文档消费规则

本仓库采用**单上下文（single-context）**结构：

```text
/
├── GLOSSARY.md
├── docs/ARCHITECTURE.md
├── backend/
└── frontend/
```

## 探索代码前先读这些文件

- 根目录 **`GLOSSARY.md`**：领域统一语言（Ubiquitous Language）与禁用同义词表。
- **`docs/ARCHITECTURE.md`**：跨模块不变量、并发加锁偏序与核心选型取舍（Why Not）。

## 遵守词汇表与架构边界

- 在 Issue 标题、重构方案、代码命名与测试断言中使用 `GLOSSARY.md` 定义的标准术语，不使用词表显式排除（`_Avoid_`）的同义词。
- 若拟议方案与 `docs/ARCHITECTURE.md` 中的既定不变量或 `Why Not` 冲突，必须显式指出冲突点与变更理由，不得静默绕过。
